# Rabbit backend deployment: Windows -> Ubuntu via SSH/SCP.
# Run from PowerShell 5.1 or PowerShell 7:
# .\Deploy-Api.ps1 -Server 192.168.1.100 -Username your-ubuntu-user
# Add -ResetDatabase to start the server from an empty database (after the usual backup). Only needed when the
# migrations have been squashed; the old database is moved into the backups folder, not deleted.

param(
    [Parameter(Mandatory = $true)]
    [string]$Server,

    [Parameter(Mandatory = $true)]
    [string]$Username,

    [int]$Port = 22,

    [switch]$ResetDatabase
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# These values become part of an SSH destination. Restrict them to simple names.
if ($Server -notmatch '^[a-zA-Z0-9.-]+$') {
    throw 'Server must be an IPv4 address or a simple DNS hostname.'
}
if ($Username -notmatch '^[a-z_][a-z0-9_-]*$') {
    throw 'Username must be a standard Linux username.'
}

$root = Split-Path $PSScriptRoot -Parent
$project = Join-Path $root 'Rabbit.Api\Rabbit.Api.csproj'
if (-not (Test-Path $project)) {
    throw "Cannot find Rabbit.Api project: $project"
}

$runID = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 6)
$work = Join-Path ([IO.Path]::GetTempPath()) "rabbit-deploy-$runID"
$publish = Join-Path $work 'publish'
$archiveName = "rabbit-api-$runID.tar.gz"
$scriptName = "rabbit-install-$runID.sh"
$archive = Join-Path $work $archiveName
$installer = Join-Path $work $scriptName
$destination = "$Username@$Server"

# The Ubuntu-side installer is embedded so deployment needs only this one PS1.
$remoteScript = @'
#!/usr/bin/env bash
set -Eeuo pipefail

ARCHIVE="${1:?Pass the uploaded .tar.gz path}"
RESET_DATABASE="${2:-}"
APP_DIR=/opt/rabbit/api
RELEASE_DIR=/opt/rabbit/releases
DB_PATH=/var/lib/rabbit/rabbit.db
DB_BACKUP_DIR=/var/lib/rabbit/backups
STAMP=$(date -u +%Y%m%d-%H%M%S)
OLD_DIR="$RELEASE_DIR/api-$STAMP"

mkdir -p "$RELEASE_DIR"
STAGE=$(mktemp -d /opt/rabbit/.rabbit-next.XXXXXXXX)
STOPPED=false
SWAPPED=false

on_exit() {
    code=$1
    if [ "$code" -ne 0 ]; then
        echo "Rabbit deployment failed (exit $code)." >&2
        if [ "$STOPPED" = true ] && [ "$SWAPPED" = false ]; then
            # Failure before installing the new binaries: restart the old app.
            if [ ! -d "$APP_DIR" ] && [ -d "$OLD_DIR" ]; then
                mv "$OLD_DIR" "$APP_DIR"
            fi
            systemctl start rabbit-api || true
        elif [ "$SWAPPED" = true ]; then
            echo "New files were installed, but startup/health failed." >&2
            echo "Previous binaries: $OLD_DIR" >&2
            echo "Do not blindly restore binaries: a database migration may have run." >&2
            echo "Inspect: journalctl -u rabbit-api -n 80 --no-pager" >&2
        fi
    fi
    if [ -d "$STAGE" ]; then
        rm -rf "$STAGE"
    fi
}
trap 'on_exit $?' EXIT

if [ ! -f "$APP_DIR/Rabbit.Api.dll" ]; then
    echo "Expected existing application at $APP_DIR/Rabbit.Api.dll" >&2
    exit 1
fi

if [ ! -f "$ARCHIVE" ]; then
    echo "Deployment archive not found: $ARCHIVE" >&2
    exit 1
fi

# Unpack and validate the new build BEFORE interrupting the live service.
tar -xzf "$ARCHIVE" -C "$STAGE"
if [ ! -f "$STAGE/Rabbit.Api.dll" ]; then
    echo 'New archive does not contain Rabbit.Api.dll.' >&2
    exit 1
fi
chown -R root:root "$STAGE"

# Existing production database is mandatory. Never silently initialise a new one.
if [ ! -f "$DB_PATH" ]; then
    echo "Production database missing: $DB_PATH. Refusing deployment." >&2
    exit 1
fi

# Preserve server-side configuration instead of replacing it with developer settings.
shopt -s nullglob
for config in "$APP_DIR"/appsettings*.json; do
    cp -a "$config" "$STAGE/$(basename "$config")"
done
shopt -u nullglob

if [ -f "$DB_PATH" ] && ! command -v sqlite3 >/dev/null 2>&1; then
    echo 'sqlite3 is required for a safe pre-deployment database backup.' >&2
    echo 'Install it with: sudo apt install sqlite3' >&2
    exit 1
fi

# Pick up any edits to rabbit-api.service or its drop-ins, so the new build starts with the current unit.
systemctl daemon-reload

printf 'Stopping Rabbit.Api...\n'
systemctl stop rabbit-api
STOPPED=true

if [ -f "$DB_PATH" ]; then
    install -d -o rabbit -g rabbit -m 700 "$DB_BACKUP_DIR"
    DB_BACKUP="$DB_BACKUP_DIR/rabbit-$STAMP.db"
    printf 'Backing up SQLite to %s\n' "$DB_BACKUP"
    sudo -u rabbit sqlite3 "$DB_PATH" ".backup '$DB_BACKUP'"
    if [ "$(sqlite3 "$DB_BACKUP" 'PRAGMA quick_check;')" != 'ok' ]; then
        echo 'Database backup did not pass SQLite quick_check.' >&2
        exit 1
    fi
    # Keep the newest 10 pre-deployment backups (the nightly ones on the backup drive go further back).
    # Only these timestamped files; rabbit-before-reset-* are kept until removed by hand.
    find "$DB_BACKUP_DIR" -maxdepth 1 -type f -name 'rabbit-[0-9]*.db' -printf '%T@ %p\n' \
        | sort -rn | tail -n +11 | cut -d' ' -f2- | while IFS= read -r old; do rm -f -- "$old"; done
else
    printf 'No existing SQLite database found; skipping backup.\n'
fi

if [ "$RESET_DATABASE" = '--reset-database' ] && [ -f "$DB_PATH" ]; then
    # Keep the old database beside the backups; the new build creates a fresh one on startup.
    printf 'Resetting database: moving it to %s\n' "$DB_BACKUP_DIR/rabbit-before-reset-$STAMP.db"
    mv "$DB_PATH" "$DB_BACKUP_DIR/rabbit-before-reset-$STAMP.db"
    rm -f "$DB_PATH-wal" "$DB_PATH-shm"
fi

printf 'Installing new Rabbit.Api...\n'
mv "$APP_DIR" "$OLD_DIR"
mv "$STAGE" "$APP_DIR"
SWAPPED=true

printf 'Starting Rabbit.Api...\n'
systemctl start rabbit-api

# Verify startup and a responding HTTP health endpoint.
for attempt in {1..15}; do
    if curl --fail --silent --show-error --max-time 3 \
        http://127.0.0.1:5180/health >/dev/null 2>&1; then
        printf 'Deployment successful.\n'
        printf 'Previous application: %s\n' "$OLD_DIR"
        if [ -n "${DB_BACKUP:-}" ]; then
            printf 'SQLite backup: %s\n' "$DB_BACKUP"
        fi
        # Retain at most five previous API builds (not database backups).
        find "$RELEASE_DIR" -maxdepth 1 -mindepth 1 -type d -name 'api-*' \
            -printf '%T@ %p\n' | sort -rn | tail -n +6 | cut -d' ' -f2- \
            | while IFS= read -r old; do rm -rf -- "$old"; done
        rm -f "$ARCHIVE" "${BASH_SOURCE[0]}"
        exit 0
    fi
    sleep 2
done

echo 'Health endpoint did not become available.' >&2
journalctl -u rabbit-api -n 40 --no-pager >&2 || true
exit 1
'@

if ($ResetDatabase) {
    Write-Warning 'This operation moves the live SQLite database and starts Rabbit with an empty database.'
    $confirmation = Read-Host 'Type RESET RABBIT DATABASE to confirm'
    if ($confirmation -cne 'RESET RABBIT DATABASE') {
        throw 'Database reset cancelled.'
    }
}

try {
    New-Item -ItemType Directory -Path $publish -Force | Out-Null

    # Stop before touching the server if the EF model has changed without a migration:
    # the new build would refuse to migrate and fail to start on Ubuntu.
    Write-Host '[1/5] Checking for model changes without a migration...'
    & dotnet ef --version *> $null
    if ($LASTEXITCODE -ne 0) {
        throw 'dotnet-ef is not installed. Run: dotnet tool update --global dotnet-ef --version 10.*'
    }
    & dotnet ef migrations has-pending-model-changes --project $project
    if ($LASTEXITCODE -ne 0) {
        throw ('The database model has changes without a migration (or the project did not build). ' +
            'From backend\Rabbit.Api run: dotnet ef migrations add <Name>, review and commit it, then deploy again.')
    }

    Write-Host '[2/5] Publishing Rabbit.Api for Ubuntu (linux-x64)...'
    & dotnet publish $project -c Release -r linux-x64 --self-contained false -o $publish
    if ($LASTEXITCODE -ne 0) {
        throw 'dotnet publish failed.'
    }

    Write-Host '[3/5] Packaging published application...'
    & tar -czf $archive -C $publish .
    if ($LASTEXITCODE -ne 0) {
        throw 'tar packaging failed.'
    }

    # UTF-8 without BOM; important for a Bash script created by PowerShell 5.1.
    $utf8NoBOM = New-Object System.Text.UTF8Encoding($false)
    [IO.File]::WriteAllText($installer, ($remoteScript -replace "`r`n", "`n"), $utf8NoBOM)

    Write-Host "[4/5] Uploading files to $destination..."
    # Relative paths prevent SCP from mistaking a Windows drive letter for a host.
    Push-Location $work
    try {
        & scp -P $Port ".\$archiveName" ".\$scriptName" "${destination}:~/"
        if ($LASTEXITCODE -ne 0) {
            throw 'SCP upload failed.'
        }
    }
    finally {
        Pop-Location
    }

    Write-Host '[5/5] Backing up, installing, restarting and verifying on Ubuntu...'
    # -tt allows sudo to prompt for a password over SSH if necessary.
    $resetArgument = if ($ResetDatabase) { ' --reset-database' } else { '' }
    if ($ResetDatabase) {
        Write-Host 'The server database will be reset (the old one is kept in /var/lib/rabbit/backups).'
    }
    & ssh -tt -p $Port $destination "sudo bash ~/$scriptName ~/$archiveName$resetArgument"
    if ($LASTEXITCODE -ne 0) {
        throw 'Remote deployment failed. Review the Ubuntu output above.'
    }

    Write-Host 'Rabbit.Api deployed successfully.'
}
finally {
    if (Test-Path $work) {
        Remove-Item -Path $work -Recurse -Force
    }
}

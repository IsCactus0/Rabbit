param(
    [string]$Server = 'rabbit',
    [string]$Username = 'isaac',
    [int]$Port = 22
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($Server -notmatch '^[a-zA-Z0-9.-]+$') { throw 'Invalid server name.' }
if ($Username -notmatch '^[a-z_][a-z0-9_-]*$') { throw 'Invalid Linux username.' }
if ($Port -lt 1 -or $Port -gt 65535) { throw 'Invalid SSH port.' }

$root = Split-Path $PSScriptRoot -Parent
$project = Join-Path $root 'Rabbit.Monitor/Rabbit.Monitor.csproj'
if (-not (Test-Path $project)) { throw "Project not found: $project" }

$id = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 6)
$work = Join-Path ([IO.Path]::GetTempPath()) "rabbit-monitor-$id"
$publish = Join-Path $work 'publish'
$archiveName = "rabbit-monitor-$id.tar.gz"
$installerName = "rabbit-monitor-install-$id.sh"
$archive = Join-Path $work $archiveName
$installer = Join-Path $work $installerName
$destination = "$Username@$Server"

$remoteScript = @'
#!/usr/bin/env bash
set -Eeuo pipefail

ARCHIVE="${1:?Missing archive path}"
APP=/opt/rabbit/monitor
RELEASES=/opt/rabbit/releases
SERVICE=rabbit-monitor.service
STAMP=$(date -u +%Y%m%d-%H%M%S)-$$
PREVIOUS="$RELEASES/monitor-$STAMP"

[ -f "$APP/Rabbit.Monitor.dll" ] || { echo 'Current Monitor installation not found.' >&2; exit 1; }
[ -f "$ARCHIVE" ] || { echo 'Upload archive missing.' >&2; exit 1; }
mkdir -p "$RELEASES"
STAGE=$(mktemp -d /opt/rabbit/.monitor-next.XXXXXXXX)
SWAPPED=false

cleanup() {
    rc=$?
    trap - EXIT
    if [ "$rc" -ne 0 ] && [ "$SWAPPED" = true ]; then
        echo 'Monitor failed to start; restoring previous binaries.' >&2
        systemctl stop "$SERVICE" || true
        if [ -d "$APP" ]; then mv "$APP" "$RELEASES/monitor-failed-$STAMP"; fi
        if [ -d "$PREVIOUS" ]; then mv "$PREVIOUS" "$APP"; fi
        systemctl start "$SERVICE" || true
    fi
    if [ -d "$STAGE" ]; then rm -rf -- "$STAGE"; fi
    exit "$rc"
}
trap cleanup EXIT

tar -xzf "$ARCHIVE" -C "$STAGE"
[ -f "$STAGE/Rabbit.Monitor.dll" ] || { echo 'Monitor DLL missing from archive.' >&2; exit 1; }

# Keep production settings; these override published local appsettings files.
shopt -s nullglob
for config in "$APP"/appsettings*.json; do
    cp -a "$config" "$STAGE/$(basename "$config")"
done
shopt -u nullglob
chown -R root:root "$STAGE"

systemctl daemon-reload
systemctl stop "$SERVICE"
mv "$APP" "$PREVIOUS"
mv "$STAGE" "$APP"
SWAPPED=true
systemctl start "$SERVICE"

for attempt in {1..15}; do
    if curl --fail --silent --show-error --max-time 3 \
        http://127.0.0.1:5181/api/status >/dev/null 2>&1; then
        echo 'Rabbit Monitor is healthy.'
        # Retain the five newest good Monitor releases, excluding failed builds.
        find "$RELEASES" -maxdepth 1 -mindepth 1 -type d -name 'monitor-20*' \
            -printf '%T@ %p\n' | sort -rn | tail -n +6 | cut -d' ' -f2- \
            | while IFS= read -r old; do rm -rf -- "$old"; done
        rm -f -- "$ARCHIVE" "${BASH_SOURCE[0]}"
        exit 0
    fi
    sleep 2
done

echo 'Monitor did not pass HTTP health check.' >&2
journalctl -u "$SERVICE" -n 40 --no-pager >&2 || true
exit 1
'@

try {
    New-Item -ItemType Directory -Path $publish -Force | Out-Null
    Write-Host '[1/4] Publishing Monitor...'
    & dotnet publish $project -c Release -r linux-x64 --self-contained false -o $publish
    if ($LASTEXITCODE -ne 0) { throw 'dotnet publish failed.' }

    Write-Host '[2/4] Packaging...'
    & tar -czf $archive -C $publish .
    if ($LASTEXITCODE -ne 0) { throw 'tar failed.' }

    [IO.File]::WriteAllText($installer, ($remoteScript -replace "`r`n", "`n"), (New-Object Text.UTF8Encoding($false)))
    Write-Host '[3/4] Uploading...'
    Push-Location $work
    try {
        & scp -P $Port ".\$archiveName" ".\$installerName" "${destination}:~/"
        if ($LASTEXITCODE -ne 0) { throw 'scp failed.' }
    }
    finally { Pop-Location }

    Write-Host '[4/4] Installing and verifying...'
    & ssh -tt -p $Port $destination "sudo bash ~/$installerName ~/$archiveName"
    if ($LASTEXITCODE -ne 0) { throw 'Remote Monitor deployment failed.' }
    Write-Host 'Monitor deployed successfully.'
}
finally {
    if (Test-Path $work) { Remove-Item $work -Recurse -Force }
}

# Rabbit server snapshot: a READ-ONLY look at what's on the Ubuntu server, copied to this PC.
#
#   .\Collect-ServerSnapshot.ps1                    # services, config, database summary, backups, models, logs
#   .\Collect-ServerSnapshot.ps1 -IncludeDatabase   # also a consistent copy of rabbit.db (private health data)
#
# Runs one script on the server over SSH (sudo, to read the service's config, database and logs), then copies the
# result into server-snapshot\<time>\ at the repository root, which Git ignores. Nothing on the server is changed
# apart from the script and archive it puts in your home folder and removes again. Secrets in config files (keys,
# passwords, tokens, email addresses) are replaced with <redacted> before they leave the server.
# Without changing the execution policy: "Snapshot Rabbit.cmd" in backend\, or
#   powershell -ExecutionPolicy Bypass -File .\Collect-ServerSnapshot.ps1

param(
    [string]$Server = 'rabbit',
    [string]$Username = 'isaac',
    [int]$Port = 22,
    [switch]$IncludeDatabase
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# These values become part of an SSH destination. Restrict them to simple names.
if ($Server -notmatch '^[a-zA-Z0-9.-]+$') { throw 'Server must be an IPv4 address or a simple DNS hostname.' }
if ($Username -notmatch '^[a-z_][a-z0-9_-]*$') { throw 'Username must be a standard Linux username.' }

$repository = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$runID = $stamp + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 6)
$destination = "$Username@$Server"
$scriptName = "rabbit-snapshot-$runID.sh"
$archiveName = "rabbit-snapshot-$runID.tar.gz"
$work = Join-Path ([IO.Path]::GetTempPath()) "rabbit-snapshot-$runID"
$output = Join-Path $repository "server-snapshot\$stamp"

# The Ubuntu side, embedded so this one file is all that's needed. It only reads.
$remoteScript = @'
#!/usr/bin/env bash
set -uo pipefail
umask 077

ARCHIVE="${1:?Pass the archive path}"
INCLUDE_DATABASE="${2:-}"
OWNER="${SUDO_USER:-root}"
DB=/var/lib/rabbit/rabbit.db
OUT=$(mktemp -d /tmp/rabbit-snapshot.XXXXXXXX)
trap 'rm -rf "$OUT"' EXIT

# Values of anything that looks secret become <redacted>: KEY=VALUE lines (env files, systemd units) and JSON.
SECRET='(PASS(WORD|WD)?|SECRET|TOKEN|KEY|EMAIL|CREDENTIAL|CONNECTIONSTRING)'
# Carriage returns count as line breaks too (systemd accepts them in env files).
redact() { sed 's/\r$//' | tr '\r' '\n' | sed -E "s/^([[:space:]]*(export[[:space:]]+)?(Environment=)?\"?[A-Za-z0-9_.:-]*${SECRET}[A-Za-z0-9_.:-]*\"?[[:space:]]*=).*/\1<redacted>/I"; }
redact_json() {
    python3 - "$1" <<'PY'
import json, re, sys
pattern = re.compile(r'(pass(word|wd)?|secret|token|key|email|credential|connectionstring)', re.I)
def walk(value):
    if isinstance(value, dict):
        return {k: ('<redacted>' if pattern.search(k) and not isinstance(v, (dict, list)) else walk(v)) for k, v in value.items()}
    if isinstance(value, list):
        return [walk(v) for v in value]
    return value
try:
    with open(sys.argv[1], encoding='utf-8-sig') as f:
        print(json.dumps(walk(json.load(f)), indent=2))
except Exception as e:
    print(f'(could not read {sys.argv[1]}: {e})')
PY
}
section() { printf '\n== %s\n' "$1"; }
run() { printf '$ %s\n' "$*"; "$@" 2>&1; }
sql() { printf '\n-- %s\n' "$1"; sqlite3 -readonly -header -column "$DB" "$1" 2>&1; }

{
    section 'Host'
    run hostname; run date; run uptime; run lsb_release -ds
    section 'Resources'
    run free -m; run df -h / /var/lib/rabbit /mnt/rabbit-backup
    section '.NET'
    run dotnet --list-runtimes
    section 'Tailscale'
    run tailscale status --self --peers=false
    run tailscale serve status
} > "$OUT/01-host.txt"

{
    section 'Services'
    run systemctl status rabbit-api rabbit-monitor --no-pager --lines=0
    section 'Timers'
    systemctl list-timers --all --no-pager 2>&1 | grep -i -E 'NEXT|rabbit|backup' || true
    section 'Unit files (secrets redacted)'
    systemctl cat rabbit-api rabbit-monitor --no-pager 2>&1 | redact
    section 'Deployed API'
    run ls -la --time-style=long-iso /opt/rabbit/api
    run sha256sum /opt/rabbit/api/Rabbit.Api.dll
    run ls -la --time-style=long-iso /opt/rabbit/releases /opt/rabbit/monitor
} > "$OUT/02-services.txt"

mkdir -p "$OUT/config"
for f in /opt/rabbit/api/appsettings*.json /opt/rabbit/monitor/appsettings*.json; do
    [ -f "$f" ] && redact_json "$f" > "$OUT/config/$(basename "$(dirname "$f")")-$(basename "$f")"
done
for f in /etc/rabbit-api.env /etc/rabbit-monitor.env; do
    [ -f "$f" ] && redact < "$f" > "$OUT/config/$(basename "$f").txt"
done

{
    section "Database ($DB)"
    run ls -la --time-style=long-iso /var/lib/rabbit
    sql 'SELECT MigrationId, ProductVersion FROM __EFMigrationsHistory ORDER BY MigrationId;'
    printf '\n-- Row counts\n'
    for t in $(sqlite3 -readonly "$DB" "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name;"); do
        printf '%-32s %s\n' "$t" "$(sqlite3 -readonly "$DB" "SELECT COUNT(*) FROM \"$t\";")"
    done
    sql "SELECT Source, Stream, COUNT(*) AS Readings,
                datetime(MIN(TimestampUnixMs)/1000,'unixepoch','localtime') AS First,
                datetime(MAX(TimestampUnixMs)/1000,'unixepoch','localtime') AS Last,
                datetime(MAX(ReceivedAtUnixMs)/1000,'unixepoch','localtime') AS LastReceived
         FROM GlucoseMeasurements GROUP BY Source, Stream;"
    sql "SELECT Source, COUNT(*) AS Readings,
                datetime(MAX(TimestampUnixMs)/1000,'unixepoch','localtime') AS Last
         FROM GlucoseMeasurements GROUP BY Source;"
    sql "SELECT datetime(LastAttemptAtUnixMs/1000,'unixepoch','localtime') AS LastAttempt, LastAttemptSucceeded,
                datetime(LastSuccessAtUnixMs/1000,'unixepoch','localtime') AS LastSuccess, ConsecutiveFailures,
                LastErrorType, LastFetched, LastInserted, LastUpdated, LastUnchanged
         FROM GlucoseCollectionStatuses;"
    sql "SELECT f.ModelID, f.ModelVersion, f.FeatureVersion, f.HorizonMinutes, COUNT(*) AS Forecasts,
                SUM(e.Status = 'matched') AS Matched, SUM(e.Status = 'missing') AS Missing, SUM(e.Status = 'gap') AS Gap,
                SUM(e.ForecastID IS NULL) AS Pending,
                ROUND(AVG(CASE WHEN e.Status = 'matched' THEN ABS(e.ErrorMmolL) END), 3) AS MAE,
                datetime(MAX(f.OriginTimestampUnixMs)/1000,'unixepoch','localtime') AS LastOrigin
         FROM ShadowForecasts f LEFT JOIN ShadowForecastEvaluations e ON e.ForecastID = f.ID
         GROUP BY 1, 2, 3, 4 ORDER BY 1, 2, 3, 4;"
    sql "SELECT COUNT(*) AS Meals, SUM(DeletedAtUnixMs IS NOT NULL) AS Deleted,
                datetime(MAX(TimestampUnixMs)/1000,'unixepoch','localtime') AS LastMeal FROM MealEntries;"
    sql "SELECT Kind, COUNT(*) AS Revisions FROM RecordRevisions GROUP BY Kind;"
    sql 'PRAGMA quick_check;'
} > "$OUT/03-database.txt"

{
    section 'Pre-deployment database backups'
    run ls -la --time-style=long-iso /var/lib/rabbit/backups
    section 'Backup drive'
    run findmnt /mnt/rabbit-backup
    ls -la --time-style=long-iso /mnt/rabbit-backup/rabbit 2>&1 | tail -n 40
    section 'State files'
    for f in /var/lib/rabbit/backup-state.json /var/lib/rabbit/reference/state.json /var/lib/rabbit/state.json; do
        [ -f "$f" ] && { printf '\n-- %s\n' "$f"; redact_json "$f"; }
    done
} > "$OUT/04-backups.txt"

{
    section 'ML files'
    find /var/lib/rabbit -maxdepth 3 \( -path /var/lib/rabbit/backups -o -path '*/ml-venv/*' \) -prune -o \
        \( -name '*.py' -o -name '*.joblib' -o -name '*.json' -o -name '*.csv' \) -printf '%TY-%Tm-%Td %TH:%TM  %10s  %p\n' 2>&1 | sort -k3
    section 'Checksums (scripts and models)'
    find /var/lib/rabbit -maxdepth 3 -path '*/ml-venv' -prune -o \( -name '*.py' -o -name '*.joblib' \) -print0 2>/dev/null \
        | xargs -0 -r sha256sum
    section 'ML environment'
    run /var/lib/rabbit/ml-venv/bin/python --version
    run /var/lib/rabbit/ml-venv/bin/python -m pip freeze
} > "$OUT/05-ml.txt"

{
    section 'rabbit-api warnings and errors, last 48 hours (secrets redacted)'
    journalctl -u rabbit-api --since '48 hours ago' -p warning --no-pager 2>&1 | tail -n 300 | redact
    section 'rabbit-api, last 150 lines (secrets redacted)'
    journalctl -u rabbit-api -n 150 --no-pager 2>&1 | redact
    section 'rabbit-monitor, last 40 lines'
    journalctl -u rabbit-monitor -n 40 --no-pager 2>&1 | redact
} > "$OUT/06-logs.txt"

if [ "$INCLUDE_DATABASE" = '--include-database' ]; then
    sqlite3 -readonly "$DB" ".backup '$OUT/rabbit.db'" && echo "Database copied." || echo "Database copy failed." >&2
fi

tar -czf "$ARCHIVE" -C "$OUT" .
chown "$OWNER" "$ARCHIVE"
echo "Snapshot written: $ARCHIVE"
'@

try {
    New-Item -ItemType Directory -Path $work -Force | Out-Null
    $installer = Join-Path $work $scriptName
    # UTF-8 without BOM and Unix line endings, for Bash.
    [IO.File]::WriteAllText($installer, ($remoteScript -replace "`r`n", "`n"), (New-Object System.Text.UTF8Encoding($false)))

    Write-Host "[1/4] Uploading the snapshot script to $destination..."
    Push-Location $work
    try {
        & scp -P $Port ".\$scriptName" "${destination}:~/"
        if ($LASTEXITCODE -ne 0) { throw 'SCP upload failed.' }
    } finally { Pop-Location }

    Write-Host '[2/4] Collecting on the server (sudo may ask for your password)...'
    $databaseArgument = if ($IncludeDatabase) { ' --include-database' } else { '' }
    & ssh -tt -p $Port $destination "sudo bash ~/$scriptName ~/$archiveName$databaseArgument; rm -f ~/$scriptName"
    if ($LASTEXITCODE -ne 0) { throw 'Collecting on the server failed. Review the output above.' }

    Write-Host '[3/4] Downloading...'
    Push-Location $work
    try {
        & scp -P $Port "${destination}:~/$archiveName" ".\$archiveName"
        if ($LASTEXITCODE -ne 0) { throw 'SCP download failed.' }
    } finally { Pop-Location }
    & ssh -p $Port $destination "rm -f ~/$archiveName"

    Write-Host "[4/4] Unpacking to $output..."
    New-Item -ItemType Directory -Path $output -Force | Out-Null
    & tar -xzf (Join-Path $work $archiveName) -C $output
    if ($LASTEXITCODE -ne 0) { throw 'Unpacking failed.' }

    Write-Host "Snapshot saved: $output"
    Get-ChildItem -Recurse $output | Where-Object { -not $_.PSIsContainer } |
        ForEach-Object { '  {0,10:N0}  {1}' -f $_.Length, $_.FullName.Substring($output.Length + 1) }
}
finally {
    if (Test-Path $work) { Remove-Item -Path $work -Recurse -Force }
}

param(
    [Parameter(Position = 0, Mandatory = $true)]
    [ValidateSet('api', 'monitor', 'all')]
    [string]$Component,

    [string]$Server = 'rabbit',
    [string]$Username = 'isaac',
    [int]$Port = 22,
    [switch]$ResetDatabase
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($ResetDatabase -and $Component -ne 'api') {
    throw '-ResetDatabase may only be used with the api component.'
}

function Invoke-Component([string]$Name) {
    $scriptPath = Join-Path $PSScriptRoot "Deploy-$Name.ps1"
    if (-not (Test-Path $scriptPath)) { throw "Missing script: $scriptPath" }
    $params = @{ Server = $Server; Username = $Username; Port = $Port }
    if ($Name -eq 'Api' -and $ResetDatabase) { $params.ResetDatabase = $true }
    & $scriptPath @params
    if (-not $?) { throw "$Name deployment failed." }
}

switch ($Component) {
    'api'     { Invoke-Component 'Api' }
    'monitor' { Invoke-Component 'Monitor' }
    'all' {
        # Deploy Monitor first; do not deploy API if Monitor deployment fails.
        Invoke-Component 'Monitor'
        Invoke-Component 'Api'
    }
}

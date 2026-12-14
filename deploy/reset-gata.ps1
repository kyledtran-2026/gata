<#
.SYNOPSIS
    Development only: empties the GATA database and object-store bucket, then starts GATA normally.

.DESCRIPTION
    The app container is recreated once with GATA_DEV_RESET=true, so DevReset empties the bucket and
    rebuilds the database from the migrations at startup, and then recreated again with
    GATA_DEV_RESET=false, so later restarts do not reset again.

    Place next to compose.yaml and .env. Needs the peaxy-gata-intake service to pass GATA_DEV_RESET through
    (environment: GATA_DEV_RESET: ${GATA_DEV_RESET:-false}). Works in Windows PowerShell 5.1 and
    PowerShell 7 on Windows and Linux.

.PARAMETER Yes
    Skip the confirmation prompt.
.PARAMETER TimeoutSeconds
    Seconds to wait for each start (default 120).
.PARAMETER EnvFile
    Compose env file (default .env).

.EXAMPLE
    .\reset-gata.ps1
    .\reset-gata.ps1 -Yes
#>
[CmdletBinding()]
param(
    [switch]$Yes,
    [int]$TimeoutSeconds = 120,
    [string]$EnvFile = '.env'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$Service   = 'peaxy-gata-intake'
$Started   = 'Started GataApplication in'
$ResetDone = 'gata.dev.reset: deleted'
$Failed    = 'APPLICATION FAILED TO START'

# Native commands do not throw on a non-zero exit code in Windows PowerShell 5.1, so check it here.
function Invoke-Compose {
    & docker compose --env-file $EnvFile --profile app @args
    if ($LASTEXITCODE -ne 0) { throw "docker compose $($args -join ' ') failed with exit code $LASTEXITCODE" }
}

function Get-ContainerId {
    $id = & docker compose --env-file $EnvFile --profile app ps -aq $Service
    if ($id) { "$id".Trim() }
}

# Waits until the app logs that it started, and returns its log. Throws when it logs a startup
# failure, the container stops or restarts (restart: unless-stopped turns a crash into a restart
# loop), or the timeout passes.
function Wait-ForStart {
    $id = Get-ContainerId
    if (-not $id) { throw "Container for $Service was not created" }
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $logs = ''
    while ((Get-Date) -lt $deadline) {
        # docker logs writes the app's stderr to stderr; 2>&1 keeps both. Out-String joins the lines.
        $logs = (& docker logs $id 2>&1 | Out-String)
        if ($logs.Contains($Started)) { return $logs }
        $status = (& docker inspect -f '{{.State.Status}}' $id | Out-String).Trim()
        if ($logs.Contains($Failed) -or $status -in 'exited', 'restarting', 'dead') {
            $tail = ($logs -split "`r?`n" | Select-Object -Last 40) -join [Environment]::NewLine
            throw "GATA did not start (container $status). Last log lines:$([Environment]::NewLine)$tail"
        }
        Start-Sleep -Seconds 1
    }
    $tail = ($logs -split "`r?`n" | Select-Object -Last 20) -join [Environment]::NewLine
    throw "GATA did not log '$Started' within $TimeoutSeconds s. Last log lines:$([Environment]::NewLine)$tail"
}

Push-Location $PSScriptRoot
$inReset = $false
try {
    if (-not (Test-Path $EnvFile)) { throw "Env file $EnvFile not found in $PSScriptRoot" }

    if (-not $Yes) {
        $bucket = (Select-String -Path $EnvFile -Pattern '^OBJECTSTORE_BUCKET=(.*)$' | Select-Object -First 1)
        $bucketName = if ($bucket) { $bucket.Matches[0].Groups[1].Value } else { 'gata' }
        Write-Host "This deletes EVERY customer, project, document and run in the GATA database"
        Write-Host "and EVERY object in the GATA bucket ($bucketName)."
        if ((Read-Host 'Type RESET to continue') -cne 'RESET') { Write-Host 'Cancelled.'; exit 1 }
    }

    Write-Host '1/2 Starting GATA with GATA_DEV_RESET=true ...'
    $inReset = $true
    $env:GATA_DEV_RESET = 'true'   # a shell variable wins over .env when compose fills in ${GATA_DEV_RESET}
    Invoke-Compose up -d --force-recreate $Service
    $logs = Wait-ForStart
    if (-not $logs.Contains($ResetDone)) {
        throw ("GATA started but did not reset: '$ResetDone' is not in its log. Check that compose passes " +
                "GATA_DEV_RESET to $Service, the image contains DevReset, SPRING_PROFILES_ACTIVE includes dev, " +
                "and gata.objectstore.create-bucket is true.")
    }
    ($logs -split "`r?`n" | Where-Object { $_.Contains($ResetDone) } | Select-Object -Last 1) | Write-Host
    $inReset = $false

    Write-Host '2/2 Starting GATA with GATA_DEV_RESET=false ...'
    $env:GATA_DEV_RESET = 'false'
    Invoke-Compose up -d --force-recreate $Service
    $logs = Wait-ForStart
    if ($logs.Contains($ResetDone)) {
        throw 'GATA reset again on the normal start; GATA_DEV_RESET=false did not reach the container.'
    }
    Write-Host 'Done: GATA is running on an empty database and bucket.'
}
catch {
    # The container was created with GATA_DEV_RESET=true; restart: unless-stopped would keep
    # restarting it, resetting on every attempt.
    if ($inReset) {
        Write-Warning "Stopping $Service so it does not restart with GATA_DEV_RESET=true."
        & docker compose --env-file $EnvFile --profile app stop $Service *> $null
    }
    Write-Error $_
    exit 1
}
finally {
    Remove-Item Env:GATA_DEV_RESET -ErrorAction SilentlyContinue
    Pop-Location
}

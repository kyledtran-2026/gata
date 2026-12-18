<#
.SYNOPSIS
  Refreshes runs from a step and waits until each finishes, for before/after comparisons with
  scripts/baseline-runs.sql.

.EXAMPLE
  .\scripts\refresh-runs.ps1 -RunId 0193..., 0193...
  .\scripts\refresh-runs.ps1 -RunId 0193... -FromStep 400

.NOTES
  The defaults re-run structure-dependent work without new model calls:
  - FromStep 320: tables and chunks are rebuilt from the content list, which is what code changes to
    the structure, tables, or chunking affect. MinerU (200) and image descriptions (300) are not redone.
  - Mode FAILED: only failed and missing model results are redone. Table descriptions whose content
    is unchanged are kept, step 600 keeps its question sets for unchanged chunks, and step 700
    reuses vectors by embed_sha256. A run whose output changed does make model calls for the
    changed parts, which is itself a sign the change was not neutral.
  The API key is read from -ApiKey or the GATA_API_KEY environment variable.
#>
param(
    [Parameter(Mandatory)][string[]]$RunId,
    [int]$FromStep = 320,
    [ValidateSet("FAILED", "STALE", "ALL")][string]$Mode = "FAILED",
    [string]$BaseUrl = "http://localhost:8908",
    [string]$ApiKey = $env:GATA_API_KEY,
    [int]$TimeoutMinutes = 120
)

$ErrorActionPreference = "Stop"
if (-not $ApiKey) { throw "Set -ApiKey or the GATA_API_KEY environment variable." }
$headers = @{ "X-API-Key" = $ApiKey }

foreach ($id in $RunId) {
    $status = Invoke-RestMethod -Method Post -Headers $headers `
        -Uri "$BaseUrl/api/v1/runs/$id/refresh?fromStep=$FromStep&mode=$Mode"
    Write-Host "Run $id refreshed from step $FromStep ($Mode): now at step $($status.currentStep) $($status.stepStatus)"
}

$deadline = (Get-Date).AddMinutes($TimeoutMinutes)
$pending = [System.Collections.Generic.List[string]]::new([string[]]$RunId)
while ($pending.Count -gt 0) {
    if ((Get-Date) -gt $deadline) { throw "Timed out; still running: $($pending -join ', ')" }
    Start-Sleep -Seconds 10
    foreach ($id in @($pending)) {
        $s = Invoke-RestMethod -Method Get -Headers $headers -Uri "$BaseUrl/api/v1/runs/$id"
        if ($s.stepStatus -eq "FAILED") {
            Write-Host "Run ${id}: FAILED at step $($s.currentStep) $($s.currentStepCode): $($s.error)" -ForegroundColor Red
            $pending.Remove($id) | Out-Null
        } elseif ($s.currentStep -eq 1000 -and $s.stepStatus -eq "DONE") {
            Write-Host "Run ${id}: done" -ForegroundColor Green
            $pending.Remove($id) | Out-Null
        }
    }
}
Write-Host "All runs finished. Run scripts/baseline-runs.sql and compare with the baseline export."
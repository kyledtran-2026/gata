<#
.SYNOPSIS
  Fills the gaps one step left in a project's completed runs: refreshes, in FAILED mode, only the
  active runs whose result for the step is PARTIAL or SKIPPED, and with -Wait shows each run's new
  result for the step once it completes.

.EXAMPLE
  .\scripts\intake\fill-gaps.ps1 -ProjectId 0193... -Step 600
  .\scripts\intake\fill-gaps.ps1 -ProjectId 0193... -Step 320 -Wait

.NOTES
  POST /api/v1/projects/{projectId}/refresh?fromStep=<Step>&mode=FAILED&onlyGaps=true. Mode FAILED
  redoes only the items still failed (and a SKIPPED step as a whole), so a run with three failed
  chunks makes three model calls; the later steps rebuild what those change and reuse the rest.
  Which steps have gaps: GET /api/v1/pipeline/runs?state=COMPLETED_WITH_GAPS (gapSteps), or
  GET /api/v1/metrics/coverage. Fix what caused the gaps first (model server, timeouts): the failed
  calls are in GET /api/v1/runs/{runId}/llm-failures, and replay-llm-failures.ps1 tries them on
  another model.
  The API key is read from -ApiKey or the GATA_API_KEY environment variable.
#>
param(
    [Parameter(Mandatory)][string]$ProjectId,
    [Parameter(Mandatory)][int]$Step,
    [switch]$Wait,
    [string]$BaseUrl = "http://localhost:8908",
    [string]$ApiKey = $env:GATA_API_KEY,
    [int]$TimeoutMinutes = 240
)

$ErrorActionPreference = "Stop"
if (-not $ApiKey) { throw "Set -ApiKey or the GATA_API_KEY environment variable." }
$headers = @{ "X-API-Key" = $ApiKey }

$refresh = Invoke-RestMethod -Method Post -Headers $headers `
    -Uri "$BaseUrl/api/v1/projects/$ProjectId/refresh?fromStep=$Step&mode=FAILED&onlyGaps=true"
Write-Host ("Step {0}: {1} of {2} documents have a gap and were refreshed" -f $Step, $refresh.requested.Count,
    $refresh.documents) -ForegroundColor Cyan
$refresh.requested | Format-Table -AutoSize document, runId | Out-Host
# Runs without a gap are the normal case; list only the ones that were refused for another reason.
$refused = @($refresh.skipped | Where-Object { $_.reason -notmatch "no gap to fill|no result for step" })
if ($refused.Count -gt 0) {
    Write-Host "Not refreshed:" -ForegroundColor Yellow
    $refused | Format-Table -AutoSize document, reason | Out-Host
}
if (-not $Wait -or $refresh.requested.Count -eq 0) { return }

$deadline = (Get-Date).AddMinutes($TimeoutMinutes)
$pending = [System.Collections.Generic.List[object]]::new()
$refresh.requested | ForEach-Object { $pending.Add($_) }
while ($pending.Count -gt 0) {
    if ((Get-Date) -gt $deadline) { throw "Timed out; still running: $(($pending | ForEach-Object document) -join ', ')" }
    Start-Sleep -Seconds 15
    foreach ($r in @($pending)) {
        $s = Invoke-RestMethod -Method Get -Headers $headers -Uri "$BaseUrl/api/v1/runs/$($r.runId)"
        if ($s.stepStatus -eq "FAILED") {
            Write-Host "$($r.document): FAILED at step $($s.currentStep): $($s.error)" -ForegroundColor Red
            $pending.Remove($r) | Out-Null
        } elseif ($null -ne $s.completeness) {
            $res = $s.results | Where-Object step -eq $Step
            $color = if ($s.completeness -eq "COMPLETE") { "Green" } else { "Yellow" }
            Write-Host ("{0}: {1}, step {2} {3} (coverage {4})" -f $r.document, $s.completeness, $Step, $res.status,
                $res.coverage) -ForegroundColor $color
            $pending.Remove($r) | Out-Null
        }
    }
}

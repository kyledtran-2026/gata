<#
.SYNOPSIS
  Shows the pipeline summary and the step attempts running now, refreshed every few seconds,
  from GET /api/v1/pipeline/summary and /api/v1/pipeline/active.

.EXAMPLE
  .\scripts\watch-pipeline.ps1
  .\scripts\watch-pipeline.ps1 -ProjectId 0193... -IntervalSeconds 10
  .\scripts\watch-pipeline.ps1 -Once

.NOTES
  The API key is read from -ApiKey or the GATA_API_KEY environment variable.
  A lease shown in red has run out: the worker holding the run stopped heartbeating, and another
  instance takes the run over on its next poll. "Silent" is the time since an item last finished,
  for steps that report item progress (300, 320). COMPLETED_WITH_GAPS runs are searchable but have
  a PARTIAL or SKIPPED step; the summary line says how to list them.
#>
param(
    [string]$ProjectId,
    [int]$IntervalSeconds = 5,
    [switch]$Once,
    [string]$BaseUrl = "http://localhost:8908",
    [string]$ApiKey = $env:GATA_API_KEY
)

$ErrorActionPreference = "Stop"
if (-not $ApiKey) { throw "Set -ApiKey or the GATA_API_KEY environment variable." }
$headers = @{ "X-API-Key" = $ApiKey }
$query = if ($ProjectId) { "?projectId=$ProjectId" } else { "" }

function Format-Seconds([object]$s) {
    if ($null -eq $s) { return "" }
    $t = [TimeSpan]::FromSeconds([math]::Abs([long]$s))
    $text = if ($t.TotalHours -ge 1) { "{0}h{1:00}m" -f [int][math]::Floor($t.TotalHours), $t.Minutes }
            else { "{0}m{1:00}s" -f $t.Minutes, $t.Seconds }
    if ([long]$s -lt 0) { "-$text" } else { $text }
}

while ($true) {
    $summary = Invoke-RestMethod -Headers $headers -Uri "$BaseUrl/api/v1/pipeline/summary$query"
    $active = @(Invoke-RestMethod -Headers $headers -Uri "$BaseUrl/api/v1/pipeline/active$query")

    if (-not $Once) { Clear-Host }
    $states = $summary.states.PSObject.Properties | ForEach-Object { "$($_.Name)=$($_.Value)" }
    Write-Host ("{0}  total={1}  {2}" -f ([datetime]$summary.at).ToLocalTime().ToString("HH:mm:ss"),
        $summary.total, ($states -join "  ")) -ForegroundColor Cyan
    $gaps = $summary.states.COMPLETED_WITH_GAPS
    if ($gaps -gt 0) {
        Write-Host ("{0} completed with gaps: GET /api/v1/pipeline/runs?state=COMPLETED_WITH_GAPS shows their gapSteps" -f $gaps) -ForegroundColor Yellow
    }

    if ($summary.steps.Count -gt 0) {
        $summary.steps | Format-Table -AutoSize `
            @{ n = "Step"; e = { "$($_.step) $($_.stepCode)" } },
            @{ n = "Running"; e = { "$($_.running)/$($_.limit)" } },
            queued, retryWait, held, failed | Out-Host
    }

    if ($active.Count -eq 0) {
        Write-Host "No step attempts running."
    } else {
        $active | Format-Table -AutoSize `
            @{ n = "Document"; e = { $_.document } },
            @{ n = "Step"; e = { "$($_.step) $($_.stepCode)" } },
            @{ n = "Try"; e = { $_.attempt } },
            @{ n = "Elapsed"; e = { Format-Seconds $_.elapsedSeconds } },
            @{ n = "Items"; e = { if ($null -ne $_.itemsTotal) { "$($_.itemsDone)/$($_.itemsTotal) ($($_.percent)%)" } } },
            @{ n = "Left"; e = { Format-Seconds $_.remainingSeconds } },
            @{ n = "Silent"; e = { Format-Seconds $_.sinceLastItemSeconds } },
            @{ n = "Lease"; e = { if ($_.leaseExpired) { "EXPIRED " + (Format-Seconds $_.leaseExpiresInSeconds) } else { Format-Seconds $_.leaseExpiresInSeconds } } },
            @{ n = "Worker"; e = { $_.workerId } } | Out-Host
        $active | Where-Object leaseExpired | ForEach-Object {
            Write-Host "Lease expired: $($_.document) step $($_.step) on $($_.workerId)" -ForegroundColor Red
        }
    }

    if ($Once) { break }
    Start-Sleep -Seconds $IntervalSeconds
}

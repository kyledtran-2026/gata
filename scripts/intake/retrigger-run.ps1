<#
.SYNOPSIS
  Retriggers FAILED runs from their failed step (POST /api/v1/runs/{runId}/retrigger) and,
  with -Wait, follows each run until it finishes or fails again.

.EXAMPLE
  .\retrigger-run.ps1 -RunId 01a28250-7a95-7b6d-b1af-d3f46c112f36
  .\retrigger-run.ps1 -RunId 01a28250-... -Wait
  .\unfinished-runs.ps1 | Where-Object state -eq FAILED | .\retrigger-run.ps1 -Wait

.NOTES
  The API key is read from -ApiKey or GATA_API_KEY, and the server from -BaseUrl or GATA_BASE_URL.
  Work already stored for the run is kept: step 600 asks only for the question sets still missing.
  Runs the server refuses (not FAILED, unknown, or being worked on) are reported and skipped, so
  one bad id doesn't stop the rest.
#>
param(
    [Parameter(Mandatory, ValueFromPipeline, ValueFromPipelineByPropertyName)]
    [Alias("id")]
    [string[]]$RunId,
    [switch]$Wait,
    [string]$BaseUrl = $(if ($env:GATA_BASE_URL) { $env:GATA_BASE_URL } else { "http://localhost:8908" }),
    [string]$ApiKey = $env:GATA_API_KEY,
    [int]$TimeoutMinutes = 120,
    [int]$IntervalSeconds = 10
)

begin {
    $ErrorActionPreference = "Stop"
    if (-not $ApiKey) { throw "Set -ApiKey or the GATA_API_KEY environment variable." }
    $headers = @{ "X-API-Key" = $ApiKey }
    $BaseUrl = $BaseUrl.TrimEnd("/")
    $started = [System.Collections.Generic.List[string]]::new()
    # Last step of every step list (Steps.COMPLETED, gata_last_step() in SQL).
    $completedStep = 1000

    # The server answers errors as ProblemDetail JSON; show its detail, not PowerShell's wrapper text.
    function Get-ProblemText($err) {
        $body = $err.ErrorDetails.Message
        if ($body) {
            try {
                $p = $body | ConvertFrom-Json
                if ($p.detail) { return "$($p.status) $($p.title): $($p.detail)" }
            } catch { }
            return $body
        }
        return $err.Exception.Message
    }
}

process {
    foreach ($id in $RunId) {
        try {
            $s = Invoke-RestMethod -Method Post -Headers $headers -Uri "$BaseUrl/api/v1/runs/$id/retrigger"
            Write-Host "Run ${id}: retriggered at step $($s.currentStep) $($s.currentStepCode) ($($s.stepStatus))"
            $started.Add($id)
        } catch {
            Write-Host "Run ${id}: not retriggered: $(Get-ProblemText $_)" -ForegroundColor Yellow
        }
    }
}

end {
    if (-not $Wait -or $started.Count -eq 0) { return }

    $deadline = (Get-Date).AddMinutes($TimeoutMinutes)
    $pending = [System.Collections.Generic.List[string]]::new($started)
    $lastStep = @{}
    while ($pending.Count -gt 0) {
        if ((Get-Date) -gt $deadline) { throw "Timed out after $TimeoutMinutes min; still running: $($pending -join ', ')" }
        Start-Sleep -Seconds $IntervalSeconds
        foreach ($id in @($pending)) {
            $s = Invoke-RestMethod -Method Get -Headers $headers -Uri "$BaseUrl/api/v1/runs/$id"
            $step = "$($s.currentStep) $($s.currentStepCode)"
            if ($lastStep[$id] -ne $step) {
                # Print step changes only, so a long step doesn't flood the console.
                Write-Host ("{0}  Run {1}: step {2} {3}" -f (Get-Date).ToString("HH:mm:ss"), $id, $step, $s.stepStatus)
                $lastStep[$id] = $step
            }
            if ($s.stepStatus -eq "FAILED") {
                Write-Host "Run ${id}: FAILED at step ${step}: $($s.error)" -ForegroundColor Red
                $pending.Remove($id) | Out-Null
            } elseif ($s.currentStep -eq $completedStep -and $s.stepStatus -eq "DONE") {
                Write-Host "Run ${id}: done" -ForegroundColor Green
                $pending.Remove($id) | Out-Null
            }
        }
    }
}

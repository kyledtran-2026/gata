<#
.SYNOPSIS
  Sends recorded model failures to a chat server and model of your choice, and shows what each
  returned next to how it originally failed. For trying another model on the failures before
  switching to it, or checking that a fix to the server helps.

.EXAMPLE
  .\scripts\replay-llm-failures.ps1 -RunId 01a28250-... -Server http://localhost:8789/v1
  .\scripts\replay-llm-failures.ps1 -ProjectId 0193... -Step 600 -Server https://other/v1 -Model qwen3-14b -TargetApiKey $k
  .\scripts\replay-llm-failures.ps1 -ProjectId 0193... -Kind TRUNCATED -Limit 20 -Server ... -SaveTo .\replays

.NOTES
  The GATA API key is read from -ApiKey or GATA_API_KEY, the GATA server from -BaseUrl or
  GATA_BASE_URL. -TargetApiKey is sent to the target server as a Bearer token.

  Each request is fetched from GATA as raw text and sent on unchanged (only "model" is replaced,
  by GATA, when -Model is given), so PowerShell's JSON conversion never touches the prompt, the
  schema or the sampling settings.

  Result is OK when the target finished (finish_reason "stop") with content that parses as JSON
  and has every top-level property the request's schema requires; otherwise TRUNCATED,
  INVALID_JSON, MISSING_FIELDS, EMPTY, HTTP <status>, or TIMEOUT.
#>
param(
    [Parameter(Mandatory, ParameterSetName = "Run")][string]$RunId,
    [Parameter(Mandatory, ParameterSetName = "Project")][string]$ProjectId,
    [Parameter(Mandatory)][string]$Server,
    [string]$Model,
    [string]$TargetApiKey,
    [int]$Step,
    [ValidateSet("TRUNCATED", "INVALID_JSON", "NO_USABLE_ANSWER", "REJECTED", "TIMED_OUT")][string]$Kind,
    [int]$Limit = 50,
    [int]$TimeoutSec = 600,
    [string]$SaveTo,
    [string]$BaseUrl = $(if ($env:GATA_BASE_URL) { $env:GATA_BASE_URL } else { "http://localhost:8908" }),
    [string]$ApiKey = $env:GATA_API_KEY
)

$ErrorActionPreference = "Stop"
if (-not $ApiKey) { throw "Set -ApiKey or the GATA_API_KEY environment variable." }
$gataHeaders = @{ "X-API-Key" = $ApiKey }
$targetHeaders = @{}
if ($TargetApiKey) { $targetHeaders["Authorization"] = "Bearer $TargetApiKey" }
$BaseUrl = $BaseUrl.TrimEnd("/")
$Server = $Server.TrimEnd("/")
$utf8 = New-Object System.Text.UTF8Encoding($false)
if ($SaveTo) { New-Item -ItemType Directory -Force -Path $SaveTo | Out-Null }

# Read the body as UTF-8 bytes: Windows PowerShell 5.1 guesses the charset otherwise.
function Get-Utf8Text([string]$Uri, [hashtable]$Headers) {
    $r = Invoke-WebRequest -UseBasicParsing -Headers $Headers -Uri $Uri
    return $utf8.GetString($r.RawContentStream.ToArray())
}

function Get-Query {
    $q = @()
    if ($Step) { $q += "step=$Step" }
    if ($Kind) { $q += "kind=$Kind" }
    if ($q.Count -gt 0) { "?" + ($q -join "&") } else { "" }
}

# ---------------------------------------------------------------- which failures
if ($RunId) {
    # ForEach-Object unrolls the array: Windows PowerShell 5.1's ConvertFrom-Json emits it as one object.
    $failures = @(Get-Utf8Text "$BaseUrl/api/v1/runs/$RunId/llm-failures$(Get-Query)" $gataHeaders |
        ConvertFrom-Json | ForEach-Object { $_ })
} else {
    $sep = if (Get-Query) { "&" } else { "?" }
    $page = Get-Utf8Text "$BaseUrl/api/v1/projects/$ProjectId/llm-failures$(Get-Query)${sep}limit=$Limit" $gataHeaders |
        ConvertFrom-Json
    $failures = @($page.failures)
}
$failures = @($failures | Select-Object -First $Limit)
if ($failures.Count -eq 0) { Write-Host "No recorded failures match."; return }
Write-Host "Replaying $($failures.Count) failures against $Server$(if ($Model) { " with model $Model" })"

# ---------------------------------------------------------------- replay
$results = foreach ($f in $failures) {
    $query = "?inlineImages=true"
    if ($Model) { $query += "&model=" + [uri]::EscapeDataString($Model) }
    $body = Get-Utf8Text "$BaseUrl/api/v1/runs/$($f.runId)/llm-failures/$($f.id)/request$query" $gataHeaders
    $required = @()
    $schema = ($body | ConvertFrom-Json).response_format.json_schema.schema
    if ($schema -and $schema.required) { $required = @($schema.required) }

    $result = $null; $finish = $null; $tokens = $null; $text = $null
    $watch = [Diagnostics.Stopwatch]::StartNew()
    try {
        $r = Invoke-WebRequest -UseBasicParsing -Method Post -Uri "$Server/chat/completions" -Headers $targetHeaders `
            -ContentType "application/json; charset=utf-8" -Body $utf8.GetBytes($body) -TimeoutSec $TimeoutSec
        $text = $utf8.GetString($r.RawContentStream.ToArray())
        $answer = $text | ConvertFrom-Json
        $choice = $answer.choices[0]
        $finish = $choice.finish_reason
        if ($answer.usage) { $tokens = $answer.usage.completion_tokens }
        $content = "$($choice.message.content)".Trim()
        if ($finish -eq "length") { $result = "TRUNCATED" }
        elseif (-not $content) { $result = "EMPTY" }
        else {
            # Strip a markdown fence, as GATA does, before parsing.
            $json = $content -replace '^```[a-zA-Z]*\s*', '' -replace '\s*```$', ''
            try {
                $parsed = $json | ConvertFrom-Json
                $missing = @($required | Where-Object { -not ($parsed.PSObject.Properties.Name -contains $_) })
                $result = if ($missing.Count -gt 0) { "MISSING_FIELDS" } else { "OK" }
            } catch { $result = "INVALID_JSON" }
        }
    } catch [System.Net.WebException] {
        $resp = $_.Exception.Response
        if ($resp) { $result = "HTTP $([int]$resp.StatusCode)" }
        elseif ($_.Exception.Status -eq [System.Net.WebExceptionStatus]::Timeout) { $result = "TIMEOUT" }
        else { $result = "ERROR $($_.Exception.Status)" }
    }
    $watch.Stop()

    if ($SaveTo) {
        $name = "$($f.id)"
        [IO.File]::WriteAllText((Join-Path $SaveTo "$name.request.json"), $body, $utf8)
        if ($text) { [IO.File]::WriteAllText((Join-Path $SaveTo "$name.response.json"), $text, $utf8) }
    }

    $label = "$($f.itemLabel)"
    [pscustomobject]@{
        Step     = $f.step
        Item     = if ($label.Length -gt 48) { $label.Substring(0, 45) + "..." } else { $label }
        Was      = $f.kind
        Now      = $result
        Finish   = $finish
        Tokens   = $tokens
        Seconds  = [math]::Round($watch.Elapsed.TotalSeconds, 1)
        Failure  = $f.id
    }
}

$results | Format-Table -AutoSize Step, Item, Was, Now, Finish, Tokens, Seconds, Failure | Out-Host
$ok = @($results | Where-Object Now -eq "OK").Count
Write-Host ("{0} of {1} succeeded on {2}{3}" -f $ok, $results.Count, $Server, $(if ($Model) { " with $Model" } else { "" })) `
    -ForegroundColor $(if ($ok -eq $results.Count) { "Green" } elseif ($ok -gt 0) { "Yellow" } else { "Red" })

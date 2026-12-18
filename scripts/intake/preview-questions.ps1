<#
.SYNOPSIS
  Previews hypothetical questions for a sample of a project's chunks and writes them to a
  Markdown file for review. Nothing is stored in GATA.

.EXAMPLE
  .\scripts\preview-questions.ps1 -ProjectId 0195f0c2-... -PerKind 6
  .\scripts\preview-questions.ps1 -ProjectId 0195f0c2-... -ProfileId 0196... -PerChunk 5 -Out review-5.md

.NOTES
  The API key is read from -ApiKey or the GATA_API_KEY environment variable. Each preview waits for
  the chat model, so a sample of 25 chunks takes as long as 25 model calls.
#>
param(
    [Parameter(Mandatory)][string]$ProjectId,
    [string]$BaseUrl = "http://localhost:8908",
#    [string]$ApiKey = $env:GATA_API_KEY,
    [string]$ApiKey = "change-me",
    [int]$PerKind = 6,
    [string]$ProfileId,
    [int]$PerChunk = 0,
    [string]$Out = "question-review.md"
)

$ErrorActionPreference = "Stop"
if (-not $ApiKey) { throw "Set -ApiKey or the GATA_API_KEY environment variable." }
$headers = @{ "X-API-Key" = $ApiKey }

$sample = Invoke-RestMethod -Uri "$BaseUrl/api/v1/projects/$ProjectId/question-preview/sample?perKind=$PerKind" -Headers $headers
Write-Host "Previewing $($sample.Count) chunks..."

$query = @()
if ($ProfileId) { $query += "profileId=$ProfileId" }
if ($PerChunk -gt 0) { $query += "perChunk=$PerChunk" }
$qs = if ($query.Count) { "?" + ($query -join "&") } else { "" }

$lines = [System.Collections.Generic.List[string]]::new()
$lines.Add("# Question review, project $ProjectId")
$lines.Add("")
$lines.Add("For each question: is it answered by the passage? Can it be understood without the passage? Would a user ask it? Are the likely ones first?")
$lines.Add("")

$durations = @(); $tokens = @(); $failures = 0; $i = 0
foreach ($c in $sample) {
    $i++
    Write-Host ("[{0}/{1}] {2} {3}" -f $i, $sample.Count, $c.kind, $c.chunkId)
    try {
        $p = Invoke-RestMethod -Uri "$BaseUrl/api/v1/chunks/$($c.chunkId)/question-preview$qs" -Headers $headers -TimeoutSec 900
    } catch {
        $lines.Add("## $i. $($c.kind): request failed"); $lines.Add(""); $lines.Add("``$($_.Exception.Message)``"); $lines.Add("")
        $failures++; continue
    }
    $pages = ($p.chunk.pageLabels -join ", ")
    $lines.Add("## $i. $($p.chunk.kind): $($p.chunk.document), pages $pages")
    $lines.Add("")
    $lines.Add("- Section: $($p.chunk.sectionPath)")
    $lines.Add("- Chunk: ``$($p.chunk.chunkId)``, $($p.chunk.textTokens) tokens")
    $lines.Add("- Step 600: $(if ($p.questionStep.generates) { 'generates' } else { 'skips' }) ($($p.questionStep.reason))")
    $lines.Add("- Profile: $($p.profile.name) v$($p.profile.version); model $($p.model); prompt $($p.promptVersion)")
    $lines.Add("- $($p.durationMs) ms; output tokens $($p.outputTokens); reasoning $($p.reasoningChars) chars; dropped $($p.dropped)")
    $lines.Add("")
    $lines.Add("<details><summary>Passage</summary>")
    $lines.Add("")
    $lines.Add('```')
    $lines.Add($p.chunk.header)
    $lines.Add("")
    $lines.Add($p.chunk.text)
    $lines.Add('```')
    $lines.Add("</details>")
    $lines.Add("")
    if ($p.error) {
        $lines.Add("**Failed:** $($p.error)"); $failures++
    } else {
        $n = 0
        foreach ($q in $p.questions) { $n++; $lines.Add("$n. [ ] $q") }
    }
    $lines.Add("")
    $durations += $p.durationMs
    if ($p.outputTokens) { $tokens += $p.outputTokens }
}

$avgMs = if ($durations.Count) { [math]::Round(($durations | Measure-Object -Average).Average) } else { 0 }
$avgTok = if ($tokens.Count) { [math]::Round(($tokens | Measure-Object -Average).Average) } else { 0 }
$lines.Insert(2, "Chunks: $($sample.Count); failures: $failures; average $avgMs ms and $avgTok output tokens per chunk.")
$lines.Insert(3, "")
$lines | Set-Content -Path $Out -Encoding utf8
Write-Host "Wrote $Out (average $avgMs ms, $avgTok output tokens per chunk)"

<#
.SYNOPSIS
  Runs a retrieval evaluation set against GATA and saves the report: the full JSON, and a Markdown
  summary with one row per setting of the grid, best MRR first, compared with the content-only
  settings (weight 0), and per group when the set's questions have groups.

.EXAMPLE
  .\scripts\evaluate-search.ps1 -Set src\test\resources\retrieval-eval\awe.yaml
  .\scripts\evaluate-search.ps1 -Set awe.yaml -OutDir evaluations -Name awe-grid

.NOTES
  The API key is read from -ApiKey or the GATA_API_KEY environment variable. The set's
  questionWeights and maxQuestions form the grid; include weight 0 to get the content-only
  baseline in the same report. Files are named <date>-<name>.json and .md so runs sort by date and
  can be kept next to each other.
#>
param(
    [Parameter(Mandatory)][string]$Set,
    [string]$BaseUrl = "http://localhost:8908",
    [string]$ApiKey = $env:GATA_API_KEY,
    [string]$OutDir = "evaluations",
    [string]$Name = [System.IO.Path]::GetFileNameWithoutExtension($Set)
)

$ErrorActionPreference = "Stop"
if (-not $ApiKey) { throw "Set -ApiKey or the GATA_API_KEY environment variable." }
$headers = @{ "X-API-Key" = $ApiKey }

$body = Get-Content -Path $Set -Raw -Encoding utf8
Write-Host "Evaluating $Set ..."
$report = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/v1/search/evaluate" -Headers $headers `
    -ContentType "application/yaml; charset=utf-8" -Body ([System.Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 3600

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$stem = Join-Path $OutDir ("{0}-{1}" -f (Get-Date -Format "yyyy-MM-dd-HHmm"), $Name)
$report | ConvertTo-Json -Depth 12 | Set-Content -Path "$stem.json" -Encoding utf8

$ctx = $report.context
$cutoffs = @($report.summary[0].scores.hitRate.PSObject.Properties.Name)
# Content-only MRR per mode, for the delta column.
$baseline = @{}
foreach ($s in $report.summary) {
    if ($s.setting.mode -ne "KEYWORD" -and $s.setting.questionWeight -eq 0) { $baseline[$s.setting.mode] = $s.scores.mrr }
}

$lines = [System.Collections.Generic.List[string]]::new()
$lines.Add("# Retrieval evaluation: $Name")
$lines.Add("")
$lines.Add("- Date: $(Get-Date -Format 'yyyy-MM-dd HH:mm')")
$lines.Add("- Questions: $($report.questions.Count); k = $($ctx.k); rrfK = $($ctx.rrfK)")
$lines.Add("- Question weights: $($ctx.questionWeights -join ', '); maxQuestions: $($ctx.maxQuestions -join ', ')")
if ($ctx.space) { $lines.Add("- Space: $($ctx.space.name) ($($ctx.space.fingerprint.Substring(0, 12)))") }
$lines.Add("- Chunker versions: $($ctx.chunkerVersions -join ', ')")
$lines.Add("- Took: $([math]::Round($report.tookMs / 1000, 1)) s")
$lines.Add("")
$lines.Add("| Setting | " + (($cutoffs | ForEach-Object { "Hit $_" }) -join " | ") + " | MRR | vs w0 | Missed |")
$lines.Add("|---|" + (($cutoffs | ForEach-Object { "---:" }) -join "|") + "|---:|---:|---:|")
foreach ($s in ($report.summary | Sort-Object { -$_.scores.mrr })) {
    $rates = $cutoffs | ForEach-Object { "{0:N3}" -f $s.scores.hitRate.$_ }
    $delta = ""
    if ($s.setting.questionWeight -gt 0 -and $baseline.ContainsKey($s.setting.mode)) {
        $delta = "{0:+0.000;-0.000;0.000}" -f ($s.scores.mrr - $baseline[$s.setting.mode])
    }
    $lines.Add("| $($s.setting.name) | " + ($rates -join " | ") + (" | {0:N3} | {1} | {2} |" -f $s.scores.mrr, $delta, $s.scores.missed))
}

# Per group: one column per group, each cell "hit@5 / MRR", settings in grid order. A group's
# summary lists the settings in the same order as the overall summary.
$groups = @($report.groups)
if ($groups.Count -gt 0) {
    $cut = if ($cutoffs -contains "@5") { "@5" } else { $cutoffs[-1] }
    $lines.Add("")
    $lines.Add("## By group")
    $lines.Add("")
    $lines.Add("Each cell is hit rate $cut / MRR; n is the number of questions in the group.")
    $lines.Add("")
    $lines.Add("| Setting | " + (($groups | ForEach-Object { "$($_.group) (n=$($_.questions))" }) -join " | ") + " |")
    $lines.Add("|---|" + (($groups | ForEach-Object { "---:" }) -join "|") + "|")
    for ($i = 0; $i -lt $report.summary.Count; $i++) {
        $cells = $groups | ForEach-Object {
            $g = $_.summary[$i].scores
            "{0:N3} / {1:N3}" -f $g.hitRate.$cut, $g.mrr
        }
        $lines.Add("| $($report.summary[$i].setting.name) | " + ($cells -join " | ") + " |")
    }
}

# Questions where the best question setting and the content-only setting disagree most.
$best = ($report.summary | Where-Object { $_.setting.questionWeight -gt 0 } | Sort-Object { -$_.scores.mrr } | Select-Object -First 1)
if ($best) {
    $baseName = "$($best.setting.mode) w0"
    $lines.Add("")
    $lines.Add("## $($best.setting.name) against $baseName")
    $lines.Add("")
    $lines.Add("First relevant rank per question where they differ (0: not in the top k).")
    $lines.Add("")
    $lines.Add("| Question | $baseName | $($best.setting.name) | Matched question at rank 1 |")
    $lines.Add("|---|---:|---:|---|")
    foreach ($q in $report.questions) {
        $a = $q.firstRelevant.$baseName; $b = $q.firstRelevant.($best.setting.name)
        if ($null -ne $a -and $a -ne $b) {
            $top = $q.top.($best.setting.name) | Select-Object -First 1
            $matched = if ($top -and $top.matchedQuestion) { $top.matchedQuestion } else { "" }
            $label = if ($q.group) { "[$($q.group)] $($q.id)" } else { $q.id }
            $lines.Add("| ${label}: $($q.question) | $a | $b | $matched |")
        }
    }
}

# Questions no setting found: the first place to look when a group scores low.
$missed = @($report.questions | Where-Object { @($_.firstRelevant.PSObject.Properties.Value | Where-Object { $_ -gt 0 }).Count -eq 0 })
if ($missed.Count -gt 0) {
    $lines.Add("")
    $lines.Add("## Not found by any setting")
    $lines.Add("")
    foreach ($q in $missed) {
        $label = if ($q.group) { "[$($q.group)] $($q.id)" } else { $q.id }
        $lines.Add("- ${label}: $($q.question)")
    }
}

$lines | Set-Content -Path "$stem.md" -Encoding utf8
Write-Host "Wrote $stem.json and $stem.md"

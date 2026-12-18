# Check if the API key is set
if ([string]::IsNullOrWhiteSpace($env:VLLM_API_KEY)) {
    Write-Host "ERROR: VLLM_API_KEY environment variable is not set." -ForegroundColor Red
    Write-Host "Set it with: `$env:VLLM_API_KEY = 'your-key-here'" -ForegroundColor Yellow
    exit 1
}

$headers = @{
    Authorization = "Bearer $env:VLLM_API_KEY"
}

Write-Host "Check access to LLM_CHAT and LLM_VISION (should be gemma4)" -ForegroundColor Cyan
try {
    $response = Invoke-RestMethod -Uri "https://kylegov-api.peaxy.net/gemma4/v1/models" `
        -Headers $headers -SkipCertificateCheck -Method Get
    $response | ConvertTo-Json -Depth 5
} catch {
    Write-Host "Request failed: $($_.Exception.Message)" -ForegroundColor Red
}

Write-Host ""   # empty line between the two queries

Write-Host "Check access to LLM_EMBEDDING (should be Qwen3)" -ForegroundColor Cyan
try {
    $response = Invoke-RestMethod -Uri "https://kylegov-api.peaxy.net/embedding/v1/models" `
        -Headers $headers -SkipCertificateCheck -Method Get
    $response | ConvertTo-Json -Depth 5
} catch {
    Write-Host "Request failed: $($_.Exception.Message)" -ForegroundColor Red
}
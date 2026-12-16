# Run-GataIntakeIntegrationTests.ps1
# Wrapper script to run Maven integration tests for the gata-intake module.
#
# Usage:
#   .\Run-GataIntakeIntegrationTests.ps1
#   .\Run-GataIntakeIntegrationTests.ps1 -ProjectPath "C:\path\to\your\project"
#   .\Run-GataIntakeIntegrationTests.ps1 -AdditionalArgs "-DskipTests=false"

param(
    [string]$ProjectPath = ".",
    [string]$AdditionalArgs = ""
)

# Ensure we're in the correct directory
if ($ProjectPath -ne ".") {
    if (-not (Test-Path $ProjectPath)) {
        Write-Error "Project path does not exist: $ProjectPath"
        exit 1
    }
    Set-Location -Path $ProjectPath
}

# Check if Maven is available
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    Write-Error "Maven (mvn) is not found in PATH. Please ensure Maven is installed and added to your PATH."
    exit 1
}

Write-Host "Running integration tests for gata-intake..." -ForegroundColor Cyan
Write-Host "Command: mvn test -pl gata-intake -am -Pintegration $AdditionalArgs" -ForegroundColor DarkGray
Write-Host ""

# Build and execute the command
$mvnArgs = @("test", "-pl", "gata-intake", "-am", "-Pintegration")
if ($AdditionalArgs) {
    $mvnArgs += $AdditionalArgs.Split(" ", [System.StringSplitOptions]::RemoveEmptyEntries)
}

& mvn @mvnArgs

$exitCode = $LASTEXITCODE

if ($exitCode -ne 0) {
    Write-Host "`nIntegration tests failed with exit code $exitCode" -ForegroundColor Red
    exit $exitCode
} else {
    Write-Host "`nIntegration tests completed successfully." -ForegroundColor Green
    exit 0
}

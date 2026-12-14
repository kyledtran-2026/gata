# Dot-source the environment script to prevent missing variable warnings from Docker Compose

# Check if the container is running or exists
$container = docker ps -a --filter "name=peaxy-gata-intake" -q

if ($container) {
    Write-Host "Stopping and removing peaxy-gata-intake container..." -ForegroundColor Yellow
    docker compose down peaxy-gata-intake
    Write-Host "peaxy-gata-intake server stopped successfully." -ForegroundColor Green
} else {
    Write-Host "peaxy-gata-intake is not currently running." -ForegroundColor Cyan
}
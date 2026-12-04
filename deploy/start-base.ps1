# start_base.ps1
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

& "$PSScriptRoot\start-db.ps1" -d
& "$PSScriptRoot\start-minio.ps1" -d
& "$PSScriptRoot\start-mineru.ps1" -d


Manuel's Birthday
November 24, 1972

docker run --rm --network gata_default -e PGPASSWORD='postgres' pgvector/pgvector:pg18 psql -h pgvector-gata -U postgres -d gata -c "select 1"
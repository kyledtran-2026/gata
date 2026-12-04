# Check if vllm-server container is running using native Docker filtering
$hash = docker ps --filter "name=kdt-gata" -q

if (-not $hash) {
    # Apply environment changes and start/recreate the container
    docker compose --env-file .env up $args --force-recreate kdt-gata
}
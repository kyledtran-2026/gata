#!/usr/bin/env bash
# Development only: empties the GATA database and object-store bucket, then starts GATA normally.
#
# How: the app container is recreated once with GATA_DEV_RESET=true, so DevReset empties the bucket
# and rebuilds the database from the migrations at startup, and then recreated again with
# GATA_DEV_RESET=false, so later restarts do not reset again.
#
# Place next to compose.yaml and .env. Needs the peaxy-gata-intake service to pass GATA_DEV_RESET through
# (environment: GATA_DEV_RESET: ${GATA_DEV_RESET:-false}).
#
# Usage: ./reset-gata.sh [--yes] [--timeout SECONDS] [--env-file FILE]
#   --yes       skip the confirmation prompt
#   --timeout   seconds to wait for each start (default 120)
#   --env-file  compose env file (default .env)

set -euo pipefail

YES=false
TIMEOUT=120
ENV_FILE=.env
SERVICE=peaxy-gata-intake
STARTED='Started GataApplication in'
RESET_DONE='gata.dev.reset: deleted'
FAILED='APPLICATION FAILED TO START'

while [[ $# -gt 0 ]]; do
    case "$1" in
        --yes|-y)   YES=true ;;
        --timeout)  TIMEOUT="$2"; shift ;;
        --env-file) ENV_FILE="$2"; shift ;;
        -h|--help)  sed -n '2,14p' "$0"; exit 0 ;;
        *)          echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done

cd "$(dirname "$(readlink -f "$0")")"
[[ -f "$ENV_FILE" ]] || { echo "Env file $ENV_FILE not found in $(pwd)" >&2; exit 1; }

compose() {
    docker compose --env-file "$ENV_FILE" --profile app "$@"
}

# Prints the app container's id, or nothing when it does not exist.
container_id() {
    compose ps -aq "$SERVICE"
}

# Waits until the app logs that it started. Fails when it logs a startup failure, the container stops
# or restarts (restart: unless-stopped turns a crash into a restart loop), or the timeout passes.
wait_for_start() {
    local id status logs deadline=$((SECONDS + TIMEOUT))
    id="$(container_id)"
    [[ -n "$id" ]] || { echo "Container for $SERVICE was not created" >&2; return 1; }
    while (( SECONDS < deadline )); do
        # Captured first, then searched: 'docker logs | grep -q' fails under pipefail when grep
        # exits at the first match and docker logs gets SIGPIPE.
        logs="$(docker logs "$id" 2>&1)"
        if grep -qF "$STARTED" <<<"$logs"; then
            LAST_LOGS="$logs"
            return 0
        fi
        status="$(docker inspect -f '{{.State.Status}}' "$id")"
        if grep -qF "$FAILED" <<<"$logs" || [[ "$status" == exited || "$status" == restarting || "$status" == dead ]]; then
            echo "GATA did not start (container $status). Last log lines:" >&2
            tail -n 40 <<<"$logs" >&2
            return 1
        fi
        sleep 1
    done
    echo "GATA did not log '$STARTED' within ${TIMEOUT}s. Last log lines:" >&2
    tail -n 20 <<<"$logs" >&2
    return 1
}

if [[ "$YES" != true ]]; then
    echo "This deletes EVERY customer, project, document and run in the GATA database"
    echo "and EVERY object in the GATA bucket ($(grep -E '^OBJECTSTORE_BUCKET=' "$ENV_FILE" | cut -d= -f2- || true))."
    read -r -p "Type RESET to continue: " answer
    [[ "$answer" == RESET ]] || { echo "Cancelled."; exit 1; }
fi

# If the reset start fails, stop the container: it was created with GATA_DEV_RESET=true, and
# restart: unless-stopped would otherwise keep restarting it, resetting on every attempt.
IN_RESET=false
on_error() {
    if [[ "$IN_RESET" == true ]]; then
        echo "Stopping $SERVICE so it does not restart with GATA_DEV_RESET=true." >&2
        compose stop "$SERVICE" >/dev/null || true
    fi
}
trap on_error ERR

echo "1/2 Starting GATA with GATA_DEV_RESET=true ..."
IN_RESET=true
GATA_DEV_RESET=true compose up -d --force-recreate "$SERVICE"
wait_for_start
if ! grep -qF "$RESET_DONE" <<<"$LAST_LOGS"; then
    echo "GATA started but did not reset: '$RESET_DONE' is not in its log." >&2
    echo "Check that compose passes GATA_DEV_RESET to $SERVICE, the image contains DevReset," >&2
    echo "SPRING_PROFILES_ACTIVE includes dev, and gata.objectstore.create-bucket is true." >&2
    false
fi
grep -F "$RESET_DONE" <<<"$LAST_LOGS" | tail -n 1
IN_RESET=false

echo "2/2 Starting GATA with GATA_DEV_RESET=false ..."
GATA_DEV_RESET=false compose up -d --force-recreate "$SERVICE"
wait_for_start
if grep -qF "$RESET_DONE" <<<"$LAST_LOGS"; then
    echo "GATA reset again on the normal start; GATA_DEV_RESET=false did not reach the container." >&2
    exit 1
fi
echo "Done: GATA is running on an empty database and bucket."
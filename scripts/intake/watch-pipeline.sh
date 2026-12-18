#!/usr/bin/env bash
# Shows the pipeline summary and the step attempts running now, refreshed every few seconds,
# from GET /api/v1/pipeline/summary and /api/v1/pipeline/active.
#
# Usage:
#   ./scripts/watch-pipeline.sh
#   ./scripts/watch-pipeline.sh --project-id 0193... --interval-seconds 10
#   ./scripts/watch-pipeline.sh --once
#
# Options:
#   --project-id ID         only this project
#   --interval-seconds N    time between refreshes (5)
#   --once                  print once and exit
#   --base-url URL          GATA-IN (http://localhost:8908)
#   --api-key KEY           API key (the GATA_API_KEY environment variable)
#
# A lease shown in red has run out: the worker holding the run stopped heartbeating, and another
# instance takes the run over on its next poll. "Silent" is the time since an item last finished,
# for steps that report item progress (300, 320).
#
# Needs curl and python3.
set -euo pipefail

usage() { sed -n '2,/^set /s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }
die() { printf '%s\n' "$*" >&2; exit 1; }

project_id=
interval_seconds=5
once=false
base_url=http://localhost:8908
api_key=${GATA_API_KEY:-}
while (($# > 0)); do
    case $1 in
        -h | --help) usage; exit 0 ;;
        --once) once=true; shift; continue ;;
        --project-id | --interval-seconds | --base-url | --api-key) (($# >= 2)) || die "$1 needs a value" ;;
        *) die "Unknown option: $1 (see --help)" ;;
    esac
    case $1 in
        --project-id) project_id=$2 ;;
        --interval-seconds) interval_seconds=$2 ;;
        --base-url) base_url=$2 ;;
        --api-key) api_key=$2 ;;
    esac
    shift 2
done
[[ $interval_seconds =~ ^[0-9]+$ ]] || die "--interval-seconds must be a number"
[[ -n $api_key ]] || die "Set --api-key or the GATA_API_KEY environment variable."
query=${project_id:+?projectId=$project_id}

# Prints the response body. On an HTTP error the body (a ProblemDetail) goes to stderr and the call
# fails. The key goes through a file descriptor, so it does not show in the process list.
api() {
    local body
    if ! body=$(curl -sS --fail-with-body -H @<(printf 'X-API-Key: %s\n' "$api_key") "$@"); then
        [[ -z $body ]] || printf '%s\n' "$body" >&2
        return 1
    fi
    printf '%s' "$body"
}

# Reads [summary, active] from stdin and prints the screen.
render=$(cat <<'PY'
import json, sys
from datetime import datetime

summary, active = json.load(sys.stdin)
color = sys.stdout.isatty()

def paint(code, text):
    return f"\033[{code}m{text}\033[0m" if color else text

def seconds(s):
    if s is None:
        return ""
    minutes, sec = divmod(abs(int(s)), 60)
    hours, minutes = divmod(minutes, 60)
    text = f"{hours}h{minutes:02}m" if hours else f"{minutes}m{sec:02}s"
    return "-" + text if s < 0 else text

def table(headers, rows):
    """Columns as wide as their content; numbers right-aligned, text left-aligned."""
    cells = [["" if v is None else str(v) for v in row] for row in rows]
    widths = [max(map(len, column)) for column in zip(headers, *cells)]
    right = [isinstance(v, (int, float)) for v in rows[0]]
    print()
    for line in [headers, ["-" * len(h) for h in headers], *cells]:
        print(" ".join(c.rjust(w) if r else c.ljust(w) for c, w, r in zip(line, widths, right)).rstrip())
    print()

at = datetime.fromisoformat(summary["at"]).astimezone()
states = "  ".join(f"{name}={count}" for name, count in summary["states"].items())
print(paint(36, f"{at:%H:%M:%S}  total={summary['total']}  {states}"))
gaps = summary["states"].get("COMPLETED_WITH_GAPS", 0)
if gaps:
    print(paint(33, f"{gaps} completed with gaps: GET /api/v1/pipeline/runs?state=COMPLETED_WITH_GAPS shows their gapSteps"))

if summary["steps"]:
    table(["Step", "Running", "queued", "retryWait", "held", "failed"],
          [[f"{s['step']} {s['stepCode']}", f"{s['running']}/{s['limit']}",
            s["queued"], s["retryWait"], s["held"], s["failed"]] for s in summary["steps"]])

if not active:
    print("No step attempts running.")
else:
    rows = []
    for a in active:
        items = "" if a["itemsTotal"] is None else f"{a['itemsDone']}/{a['itemsTotal']} ({a['percent']:g}%)"
        lease = seconds(a["leaseExpiresInSeconds"])
        rows.append([a["document"], f"{a['step']} {a['stepCode']}", a["attempt"], seconds(a["elapsedSeconds"]),
                     items, seconds(a["remainingSeconds"]), seconds(a["sinceLastItemSeconds"]),
                     "EXPIRED " + lease if a["leaseExpired"] else lease, a["workerId"]])
    table(["Document", "Step", "Try", "Elapsed", "Items", "Left", "Silent", "Lease", "Worker"], rows)
    for a in active:
        if a["leaseExpired"]:
            print(paint(31, f"Lease expired: {a['document']} step {a['step']} on {a['workerId'] or ''}"))
PY
)

while true; do
    summary=$(api "$base_url/api/v1/pipeline/summary$query")
    active=$(api "$base_url/api/v1/pipeline/active$query")
    if [[ $once == false && -t 1 ]]; then clear; fi
    printf '[%s,%s]' "$summary" "$active" | python3 -c "$render"
    if [[ $once == true ]]; then break; fi
    sleep "$interval_seconds"
done

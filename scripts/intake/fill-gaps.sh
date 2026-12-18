#!/usr/bin/env bash
# Fills the gaps one step left in a project's completed runs: refreshes, in FAILED mode, only the
# active runs whose result for the step is PARTIAL or SKIPPED, and with --wait shows each run's new
# result for the step once it completes.
#
# Usage:
#   ./scripts/intake/fill-gaps.sh --project-id 0193... --step 600
#   ./scripts/intake/fill-gaps.sh --project-id 0193... --step 320 --wait
#
# Options:
#   --project-id ID        project to fill (required)
#   --step N               step whose gaps to fill, for example 300, 320, 500, 600 (required)
#   --wait                 wait for the refreshed runs and print each one's new result for the step
#   --base-url URL         GATA-IN (http://localhost:8908)
#   --api-key KEY          API key (the GATA_API_KEY environment variable)
#   --timeout-minutes N    give up waiting after this long (240)
#
# Mode FAILED redoes only the items still failed (and a SKIPPED step as a whole), so a run with three
# failed chunks makes three model calls; the later steps rebuild what those change and reuse the rest.
# Which steps have gaps: GET /api/v1/pipeline/runs?state=COMPLETED_WITH_GAPS (gapSteps), or
# GET /api/v1/metrics/coverage. Fix what caused the gaps first: the failed calls are in
# GET /api/v1/runs/{runId}/llm-failures.
#
# Needs curl and python3.
set -euo pipefail

usage() { sed -n '2,/^set /s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }
die() { printf '%s\n' "$*" >&2; exit 1; }

project_id=
step=
wait=false
base_url=http://localhost:8908
api_key=${GATA_API_KEY:-}
timeout_minutes=240
while (($# > 0)); do
    case $1 in
        -h | --help) usage; exit 0 ;;
        --wait) wait=true; shift ;;
        --project-id | --step | --base-url | --api-key | --timeout-minutes)
            (($# >= 2)) || die "$1 needs a value"
            case $1 in
                --project-id) project_id=$2 ;;
                --step) step=$2 ;;
                --base-url) base_url=$2 ;;
                --api-key) api_key=$2 ;;
                --timeout-minutes) timeout_minutes=$2 ;;
            esac
            shift 2 ;;
        *) die "Unknown option $1 (see --help)" ;;
    esac
done
[[ -n $project_id && -n $step ]] || die "--project-id and --step are required (see --help)"
[[ -n $api_key ]] || die "Set --api-key or the GATA_API_KEY environment variable."

refresh=$(curl -fsS -X POST -H "X-API-Key: $api_key" \
    "$base_url/api/v1/projects/$project_id/refresh?fromStep=$step&mode=FAILED&onlyGaps=true")
runs=$(STEP=$step python3 -c '
import json, os, sys
r = json.load(sys.stdin)
step, requested, skipped = os.environ["STEP"], r["requested"], r["skipped"]
print("Step %s: %d of %d documents have a gap and were refreshed" % (step, len(requested), r["documents"]),
      file=sys.stderr)
for x in requested:
    print("  %s  %s" % (x["document"], x["runId"]), file=sys.stderr)
refused = [x for x in skipped if "no gap to fill" not in x["reason"] and "no result for step" not in x["reason"]]
if refused:
    print("Not refreshed:", file=sys.stderr)
    for x in refused:
        print("  %s: %s" % (x["document"], x["reason"]), file=sys.stderr)
for x in requested:
    print(x["runId"] + "\t" + x["document"])
' <<<"$refresh")
[[ $wait == true && -n $runs ]] || exit 0

deadline=$(($(date +%s) + timeout_minutes * 60))
while [[ -n $runs ]]; do
    (($(date +%s) < deadline)) || die "Timed out; still running: $(cut -f2 <<<"$runs" | paste -sd, -)"
    sleep 15
    left=
    while IFS=$'\t' read -r run_id document; do
        status=$(curl -fsS -H "X-API-Key: $api_key" "$base_url/api/v1/runs/$run_id")
        line=$(STEP=$step DOC=$document python3 -c '
import json, os, sys
s = json.load(sys.stdin)
step, doc = int(os.environ["STEP"]), os.environ["DOC"]
if s["stepStatus"] == "FAILED":
    print("%s: FAILED at step %s: %s" % (doc, s["currentStep"], s["error"]))
elif s.get("completeness"):
    r = next((x for x in s["results"] if x["step"] == step), {})
    print("%s: %s, step %d %s (coverage %s)" % (doc, s["completeness"], step, r.get("status"), r.get("coverage")))
' <<<"$status")
        if [[ -n $line ]]; then echo "$line"; else left+="$run_id"$'\t'"$document"$'\n'; fi
    done <<<"$runs"
    runs=${left%$'\n'}
done

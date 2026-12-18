#!/usr/bin/env bash
# Refreshes runs from a step and waits until each finishes, for before/after comparisons with
# scripts/baseline-runs.sql.
#
# Usage:
#   ./scripts/refresh-runs.sh --run-id 0193...,0193...        # or repeat --run-id
#   ./scripts/refresh-runs.sh --run-id 0193... --from-step 400
#
# Options:
#   --run-id ID[,ID...]     runs to refresh (required)
#   --from-step N           first step to redo (320)
#   --mode MODE             FAILED, STALE or ALL (FAILED)
#   --base-url URL          GATA-IN (http://localhost:8908)
#   --api-key KEY           API key (the GATA_API_KEY environment variable)
#   --timeout-minutes N     give up after this long (120)
#
# The defaults re-run structure-dependent work without new model calls:
# - From step 320: tables and chunks are rebuilt from the content list, which is what code changes to
#   the structure, tables, or chunking affect. MinerU (200) and image descriptions (300) are not redone.
# - Mode FAILED: only failed and missing model results are redone. Table descriptions whose content
#   is unchanged are kept, step 600 keeps its question sets for unchanged chunks, and step 700
#   reuses vectors by embed_sha256. A run whose output changed does make model calls for the
#   changed parts, which is itself a sign the change was not neutral.
#
# Needs curl and python3.
set -euo pipefail

usage() { sed -n '2,/^set /s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }
die() { printf '%s\n' "$*" >&2; exit 1; }

run_ids=()
from_step=320
mode=FAILED
base_url=http://localhost:8908
api_key=${GATA_API_KEY:-}
timeout_minutes=120
while (($# > 0)); do
    case $1 in
        -h | --help) usage; exit 0 ;;
        --run-id | --from-step | --mode | --base-url | --api-key | --timeout-minutes)
            (($# >= 2)) || die "$1 needs a value" ;;
        *) die "Unknown option: $1 (see --help)" ;;
    esac
    case $1 in
        --run-id) IFS=', ' read -r -a ids <<< "$2"; run_ids+=("${ids[@]}") ;;
        --from-step) from_step=$2 ;;
        --mode) mode=${2^^} ;;
        --base-url) base_url=$2 ;;
        --api-key) api_key=$2 ;;
        --timeout-minutes) timeout_minutes=$2 ;;
    esac
    shift 2
done
((${#run_ids[@]} > 0)) || die "--run-id is required (see --help)"
[[ $from_step =~ ^[0-9]+$ ]] || die "--from-step must be a number"
[[ $timeout_minutes =~ ^[0-9]+$ ]] || die "--timeout-minutes must be a number"
[[ $mode == FAILED || $mode == STALE || $mode == ALL ]] || die "--mode must be FAILED, STALE or ALL"
[[ -n $api_key ]] || die "Set --api-key or the GATA_API_KEY environment variable."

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

# Prints the named fields of the JSON object on stdin, separated by the unit separator; null is empty.
fields() {
    python3 -c '
import json, sys
d = json.load(sys.stdin)
print("\x1f".join("" if d.get(k) is None else " ".join(str(d[k]).splitlines()) for k in sys.argv[1:]))
' "$@"
}

red='' green='' reset=''
if [[ -t 1 ]]; then red=$'\e[31m' green=$'\e[32m' reset=$'\e[0m'; fi

for id in "${run_ids[@]}"; do
    run=$(api -X POST "$base_url/api/v1/runs/$id/refresh?fromStep=$from_step&mode=$mode")
    line=$(fields currentStep stepStatus <<< "$run")
    IFS=$'\x1f' read -r step status <<< "$line"
    echo "Run $id refreshed from step $from_step ($mode): now at step $step $status"
done

deadline=$((SECONDS + timeout_minutes * 60))
pending=("${run_ids[@]}")
while ((${#pending[@]} > 0)); do
    ((SECONDS <= deadline)) || die "Timed out; still running: ${pending[*]}"
    sleep 10
    still=()
    for id in "${pending[@]}"; do
        run=$(api "$base_url/api/v1/runs/$id")
        line=$(fields currentStep stepStatus currentStepCode error <<< "$run")
        IFS=$'\x1f' read -r step status code error <<< "$line"
        if [[ $status == FAILED ]]; then
            echo "${red}Run $id: FAILED at step $step $code: $error$reset"
        elif [[ $step == 1000 && $status == DONE ]]; then
            echo "${green}Run $id: done$reset"
        else
            still+=("$id")
        fi
    done
    pending=("${still[@]}")
done
echo "All runs finished. Run scripts/baseline-runs.sql and compare with the baseline export."

#!/usr/bin/env bash
# Previews hypothetical questions for a sample of a project's chunks and writes them to a
# Markdown file for review. Nothing is stored in GATA.
#
# Usage:
#   ./scripts/preview-questions.sh --project-id 0195f0c2-... --per-kind 6
#   ./scripts/preview-questions.sh --project-id 0195f0c2-... --profile-id 0196... --per-chunk 5 --out review-5.md
#
# Options:
#   --project-id ID     project to sample (required)
#   --per-kind N        chunks of each kind (6)
#   --profile-id ID     question profile (the project's)
#   --per-chunk N       questions per chunk (the profile's)
#   --out FILE          Markdown file to write (question-review.md)
#   --base-url URL      GATA-IN (http://localhost:8908)
#   --api-key KEY       API key (the GATA_API_KEY environment variable, else the development key)
#
# Each preview waits for the chat model, so a sample of 25 chunks takes as long as 25 model calls.
#
# Needs curl and python3.
set -euo pipefail

usage() { sed -n '2,/^set /s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }
die() { printf '%s\n' "$*" >&2; exit 1; }

project_id=
per_kind=6
profile_id=
per_chunk=0
out=question-review.md
base_url=http://localhost:8908
api_key=${GATA_API_KEY:-change-me}
while (($# > 0)); do
    case $1 in
        -h | --help) usage; exit 0 ;;
        --project-id | --per-kind | --profile-id | --per-chunk | --out | --base-url | --api-key)
            (($# >= 2)) || die "$1 needs a value" ;;
        *) die "Unknown option: $1 (see --help)" ;;
    esac
    case $1 in
        --project-id) project_id=$2 ;;
        --per-kind) per_kind=$2 ;;
        --profile-id) profile_id=$2 ;;
        --per-chunk) per_chunk=$2 ;;
        --out) out=$2 ;;
        --base-url) base_url=$2 ;;
        --api-key) api_key=$2 ;;
    esac
    shift 2
done
[[ -n $project_id ]] || die "--project-id is required (see --help)"
[[ $per_kind =~ ^[0-9]+$ ]] || die "--per-kind must be a number"
[[ $per_chunk =~ ^[0-9]+$ ]] || die "--per-chunk must be a number"
[[ -n $api_key ]] || die "Set --api-key or the GATA_API_KEY environment variable."

# The key goes through a file descriptor, so it does not show in the process list.
api() { curl -sS --fail-with-body -H @<(printf 'X-API-Key: %s\n' "$api_key") "$@"; }

# Responses are kept in files: sample.json, then <n>.json or, for a failed request, <n>.error.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

api -o "$work/sample.json" "$base_url/api/v1/projects/$project_id/question-preview/sample?perKind=$per_kind" \
    || { [[ ! -s $work/sample.json ]] || printf '%s\n' "$(< "$work/sample.json")" >&2; exit 1; }
python3 -c '
import json, sys
for c in json.load(open(sys.argv[1], encoding="utf-8")):
    print(c["kind"], c["chunkId"])
' "$work/sample.json" > "$work/chunks"
mapfile -t chunks < "$work/chunks"
echo "Previewing ${#chunks[@]} chunks..."

query=
if [[ -n $profile_id ]]; then query="?profileId=$profile_id"; fi
if ((per_chunk > 0)); then query+="${query:+&}perChunk=$per_chunk"; fi
if [[ $query == perChunk* ]]; then query="?$query"; fi

i=0
for chunk in "${chunks[@]}"; do
    i=$((i + 1))
    echo "[$i/${#chunks[@]}] $chunk"
    # A failed chunk is reported in the file; the others go on.
    if api -m 900 -o "$work/$i.json" "$base_url/api/v1/chunks/${chunk##* }/question-preview$query" 2> "$work/stderr"; then
        :
    else
        mv "$work/stderr" "$work/$i.error"
    fi
done

python3 - "$work" "$project_id" "$out" <<'PY'
import json, os, sys

work, project_id, out = sys.argv[1:]

def load(name):
    with open(os.path.join(work, name), encoding="utf-8") as f:
        return json.load(f)

def text(value):
    return "" if value is None else str(value)

sample = load("sample.json")
body, durations, tokens, failures = [], [], [], 0
for i, c in enumerate(sample, 1):
    error_file = os.path.join(work, f"{i}.error")
    if os.path.exists(error_file):
        with open(error_file, encoding="utf-8") as f:
            error = " ".join(f.read().split())
        body += [f"## {i}. {c['kind']}: request failed", "", f"`{error}`", ""]
        failures += 1
        continue
    p = load(f"{i}.json")
    chunk, question_step, profile = p["chunk"], p["questionStep"], p["profile"]
    body += [
        f"## {i}. {chunk['kind']}: {chunk['document']}, pages {', '.join(chunk['pageLabels'] or [])}",
        "",
        f"- Section: {text(chunk['sectionPath'])}",
        f"- Chunk: `{chunk['chunkId']}`, {chunk['textTokens']} tokens",
        f"- Step 600: {'generates' if question_step['generates'] else 'skips'} ({text(question_step['reason'])})",
        f"- Profile: {profile['name']} v{text(profile['version'])}; model {p['model']}; prompt {p['promptVersion']}",
        f"- {p['durationMs']} ms; output tokens {text(p['outputTokens'])}; "
        f"reasoning {p['reasoningChars']} chars; dropped {p['dropped']}",
        "",
        "<details><summary>Passage</summary>",
        "",
        "```",
        text(chunk["header"]),
        "",
        text(chunk["text"]),
        "```",
        "</details>",
        "",
    ]
    if p["error"]:
        body.append(f"**Failed:** {p['error']}")
        failures += 1
    else:
        body += [f"{n}. [ ] {q}" for n, q in enumerate(p["questions"] or [], 1)]
    body.append("")
    durations.append(p["durationMs"])
    if p["outputTokens"]:
        tokens.append(p["outputTokens"])

def average(values):
    return round(sum(values) / len(values)) if values else 0

avg_ms, avg_tokens = average(durations), average(tokens)
head = [
    f"# Question review, project {project_id}",
    "",
    f"Chunks: {len(sample)}; failures: {failures}; average {avg_ms} ms and {avg_tokens} output tokens per chunk.",
    "",
    "For each question: is it answered by the passage? Can it be understood without the passage? "
    "Would a user ask it? Are the likely ones first?",
    "",
]
with open(out, "w", encoding="utf-8") as f:
    f.write("\n".join(head + body) + "\n")
print(f"Wrote {out} (average {avg_ms} ms, {avg_tokens} output tokens per chunk)")
PY

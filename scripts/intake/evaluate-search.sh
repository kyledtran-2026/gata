#!/usr/bin/env bash
# Runs a retrieval evaluation set against GATA and saves the report: the full JSON, and a Markdown
# summary with one row per setting of the grid, best MRR first, compared with the content-only
# settings (weight 0), and per group when the set's questions have groups.
#
# Usage:
#   ./scripts/evaluate-search.sh --set gata-intake/src/test/resources/retrieval-eval/authored.yaml
#   ./scripts/evaluate-search.sh --set awe.yaml --out-dir evaluations --name awe-grid
#
# Options:
#   --set FILE          evaluation set, YAML (required)
#   --out-dir DIR       folder for the reports (evaluations)
#   --name NAME         report name (the set's file name without its extension)
#   --base-url URL      GATA-IN (http://localhost:8908)
#   --api-key KEY       API key (the GATA_API_KEY environment variable)
#
# The set's questionWeights and maxQuestions form the grid; include weight 0 to get the
# content-only baseline in the same report. Files are named <date>-<name>.json and .md so runs sort
# by date and can be kept next to each other.
#
# Needs curl and python3.
set -euo pipefail

usage() { sed -n '2,/^set /s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }
die() { printf '%s\n' "$*" >&2; exit 1; }

set_file=
out_dir=evaluations
name=
base_url=http://localhost:8908
api_key=${GATA_API_KEY:-}
while (($# > 0)); do
    case $1 in
        -h | --help) usage; exit 0 ;;
        --set | --out-dir | --name | --base-url | --api-key) (($# >= 2)) || die "$1 needs a value" ;;
        *) die "Unknown option: $1 (see --help)" ;;
    esac
    case $1 in
        --set) set_file=$2 ;;
        --out-dir) out_dir=$2 ;;
        --name) name=$2 ;;
        --base-url) base_url=$2 ;;
        --api-key) api_key=$2 ;;
    esac
    shift 2
done
[[ -n $set_file ]] || die "--set is required (see --help)"
[[ -r $set_file ]] || die "Cannot read $set_file"
[[ -n $api_key ]] || die "Set --api-key or the GATA_API_KEY environment variable."
if [[ -z $name ]]; then
    name=${set_file##*/}
    name=${name%.*}
fi

response=$(mktemp)
trap 'rm -f "$response"' EXIT

echo "Evaluating $set_file ..."
# The key goes through a file descriptor, so it does not show in the process list. On an HTTP error
# the response body (a ProblemDetail) says what is wrong with the set.
if ! curl -sS --fail-with-body -m 3600 -o "$response" \
    -H @<(printf 'X-API-Key: %s\n' "$api_key") \
    -H 'Content-Type: application/yaml; charset=utf-8' \
    --data-binary "@$set_file" "$base_url/api/v1/search/evaluate"; then
    printf '%s\n' "$(< "$response")" >&2
    exit 1
fi

mkdir -p "$out_dir"
stem=$out_dir/$(date +%Y-%m-%d-%H%M)-$name
python3 - "$response" "$stem" "$name" <<'PY'
import json, sys
from datetime import datetime

response, stem, name = sys.argv[1:]
with open(response, encoding="utf-8") as f:
    report = json.load(f)
with open(f"{stem}.json", "w", encoding="utf-8") as f:
    json.dump(report, f, ensure_ascii=False, indent=2)
    f.write("\n")

def plain(value):
    """A number without a trailing .0: weights arrive as 0.0 and 0.9."""
    return str(int(value)) if isinstance(value, float) and value.is_integer() else str(value)

def rounded(value):
    return f"{value:.3f}"

def joined(values):
    return ", ".join(plain(v) for v in values)

def row(cells):
    return "| " + " | ".join(str(c) for c in cells) + " |"

def label(question):
    return f"[{question['group']}] {question['id']}" if question["group"] else question["id"]

ctx, summary, questions = report["context"], report["summary"], report["questions"]
cutoffs = list(summary[0]["scores"]["hitRate"])
by_mrr = sorted(summary, key=lambda s: -s["scores"]["mrr"])
# Content-only MRR per mode, for the delta column.
baseline = {s["setting"]["mode"]: s["scores"]["mrr"] for s in summary
            if s["setting"]["mode"] != "KEYWORD" and s["setting"]["questionWeight"] == 0}

lines = [
    f"# Retrieval evaluation: {name}",
    "",
    f"- Date: {datetime.now():%Y-%m-%d %H:%M}",
    f"- Questions: {len(questions)}; k = {ctx['k']}; rrfK = {ctx['rrfK']}",
    f"- Question weights: {joined(ctx['questionWeights'])}; maxQuestions: {joined(ctx['maxQuestions'])}",
]
if ctx["space"]:
    lines.append(f"- Space: {ctx['space']['name']} ({ctx['space']['fingerprint'][:12]})")
lines += [
    f"- Chunker versions: {joined(ctx['chunkerVersions'])}",
    f"- Took: {plain(round(report['tookMs'] / 1000, 1))} s",
    "",
    row(["Setting", *(f"Hit {c}" for c in cutoffs), "MRR", "vs w0", "Missed"]),
    "|---|" + "---:|" * (len(cutoffs) + 3),
]
for s in by_mrr:
    setting, scores = s["setting"], s["scores"]
    delta = ""
    if setting["questionWeight"] > 0 and setting["mode"] in baseline:
        delta = f"{scores['mrr'] - baseline[setting['mode']]:+.3f}"
        if float(delta) == 0:
            delta = "0.000"  # no sign on a difference that rounds to zero
    lines.append(row([setting["name"], *(rounded(scores["hitRate"][c]) for c in cutoffs),
                      rounded(scores["mrr"]), delta, scores["missed"]]))

# Per group: one column per group, each cell "hit@5 / MRR", settings in grid order. A group's
# summary lists the settings in the same order as the overall summary.
groups = report["groups"] or []
if groups:
    cut = "@5" if "@5" in cutoffs else cutoffs[-1]
    lines += [
        "",
        "## By group",
        "",
        f"Each cell is hit rate {cut} / MRR; n is the number of questions in the group.",
        "",
        row(["Setting", *(f"{g['group']} (n={g['questions']})" for g in groups)]),
        "|---|" + "---:|" * len(groups),
    ]
    for i, s in enumerate(summary):
        scores = [g["summary"][i]["scores"] for g in groups]
        lines.append(row([s["setting"]["name"],
                          *(f"{rounded(g['hitRate'][cut])} / {rounded(g['mrr'])}" for g in scores)]))

# Questions where the best question setting and the content-only setting disagree most.
best = next((s["setting"] for s in by_mrr if s["setting"]["questionWeight"] > 0), None)
if best:
    base = f"{best['mode']} w0"
    lines += [
        "",
        f"## {best['name']} against {base}",
        "",
        "First relevant rank per question where they differ (0: not in the top k).",
        "",
        row(["Question", base, best["name"], "Matched question at rank 1"]),
        "|---|---:|---:|---|",
    ]
    for q in questions:
        before, after = q["firstRelevant"].get(base), q["firstRelevant"].get(best["name"])
        if before is not None and before != after:
            top = q["top"].get(best["name"]) or [{}]
            lines.append(row([f"{label(q)}: {q['question']}", before, "" if after is None else after,
                              top[0].get("matchedQuestion") or ""]))

# Questions no setting found: the first place to look when a group scores low.
missed = [q for q in questions if not any((rank or 0) > 0 for rank in q["firstRelevant"].values())]
if missed:
    lines += ["", "## Not found by any setting", ""]
    lines += [f"- {label(q)}: {q['question']}" for q in missed]

with open(f"{stem}.md", "w", encoding="utf-8") as f:
    f.write("\n".join(lines) + "\n")
PY
echo "Wrote $stem.json and $stem.md"

"""
gata-in search evaluate

    gata-in search evaluate --set gata-intake/src/test/resources/retrieval-eval/authored.yaml
    gata-in search evaluate --set peterbilt.yaml --out-dir evaluations --name peterbilt-grid

Runs a retrieval evaluation set against GATA and saves the report: the full JSON, and a Markdown
summary with one row per setting of the grid, best MRR first, compared with the content-only
settings (weight 0), and per group when the set's questions have groups. The set's
questionWeights and maxQuestions form the grid; include weight 0 to get the content-only baseline
in the same report. Files are named <date>-<name>.json and .md so runs sort by date.
"""

from __future__ import annotations

import json
from argparse import Namespace
from datetime import datetime
from pathlib import Path
from typing import Any

from ..registry import Arg, Context, UsageError, command

EVALUATE_TIMEOUT = 3600  # seconds: a large grid runs every question once per setting


@command("search", "evaluate", "Run a retrieval evaluation set and write JSON and Markdown reports",
         Arg("set", "evaluation set, YAML", required=True, metavar="FILE"),
         Arg("out-dir", "folder for the reports", default="evaluations", metavar="DIR"),
         Arg("name", "report name (default: the set's file name without its extension)"))
def evaluate(ctx: Context, args: Namespace) -> int:
    set_file = Path(args.set)
    if not set_file.is_file():
        raise UsageError(f"Cannot read {set_file}")
    name = args.name or set_file.stem

    print(f"Evaluating {set_file} ...")
    report = ctx.client().post_bytes("/api/v1/search/evaluate", set_file.read_bytes(),
                                     "application/yaml; charset=utf-8", timeout=EVALUATE_TIMEOUT)

    now = datetime.now()
    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    stem = out_dir / f"{now:%Y-%m-%d-%H%M}-{name}"
    Path(f"{stem}.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n",
                                    encoding="utf-8", newline="\n")
    Path(f"{stem}.md").write_text(render_report(report, name, now), encoding="utf-8", newline="\n")
    print(f"Wrote {stem}.json and {stem}.md")
    return 0


def render_report(report: dict[str, Any], name: str, now: datetime) -> str:
    ctx, summary, questions = report["context"], report["summary"], report["questions"]
    cutoffs = list(summary[0]["scores"]["hitRate"])
    by_mrr = sorted(summary, key=lambda s: -s["scores"]["mrr"])
    # Content-only MRR per mode, for the delta column.
    baseline = {s["setting"]["mode"]: s["scores"]["mrr"] for s in summary
                if s["setting"]["mode"] != "KEYWORD" and s["setting"]["questionWeight"] == 0}

    lines = [
        f"# Retrieval evaluation: {name}",
        "",
        f"- Date: {now:%Y-%m-%d %H:%M}",
        f"- Questions: {len(questions)}; k = {ctx['k']}; rrfK = {ctx['rrfK']}",
        f"- Question weights: {_joined(ctx['questionWeights'])}; maxQuestions: {_joined(ctx['maxQuestions'])}",
    ]
    if ctx.get("space"):
        lines.append(f"- Space: {ctx['space']['name']} ({ctx['space']['fingerprint'][:12]})")
    lines += [
        f"- Chunker versions: {_joined(ctx['chunkerVersions'])}",
        f"- Took: {_plain(round(report['tookMs'] / 1000, 1))} s",
        "",
        _row(["Setting", *(f"Hit {c}" for c in cutoffs), "MRR", "vs w0", "Missed"]),
        "|---|" + "---:|" * (len(cutoffs) + 3),
    ]
    for s in by_mrr:
        setting, scores = s["setting"], s["scores"]
        delta = ""
        if setting["questionWeight"] > 0 and setting["mode"] in baseline:
            delta = f"{scores['mrr'] - baseline[setting['mode']]:+.3f}"
            if float(delta) == 0:
                delta = "0.000"  # no sign on a difference that rounds to zero
        lines.append(_row([setting["name"], *(_rounded(scores["hitRate"][c]) for c in cutoffs),
                           _rounded(scores["mrr"]), delta, scores["missed"]]))

    # Per group: one column per group, each cell "hit@5 / MRR", settings in grid order. A group's
    # summary lists the settings in the same order as the overall summary.
    groups = report.get("groups") or []
    if groups:
        cut = "@5" if "@5" in cutoffs else cutoffs[-1]
        lines += [
            "",
            "## By group",
            "",
            f"Each cell is hit rate {cut} / MRR; n is the number of questions in the group.",
            "",
            _row(["Setting", *(f"{g['group']} (n={g['questions']})" for g in groups)]),
            "|---|" + "---:|" * len(groups),
        ]
        for i, s in enumerate(summary):
            scores = [g["summary"][i]["scores"] for g in groups]
            lines.append(_row([s["setting"]["name"],
                               *(f"{_rounded(g['hitRate'][cut])} / {_rounded(g['mrr'])}" for g in scores)]))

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
            _row(["Question", base, best["name"], "Matched question at rank 1"]),
            "|---|---:|---:|---|",
        ]
        for q in questions:
            before, after = q["firstRelevant"].get(base), q["firstRelevant"].get(best["name"])
            if before is not None and before != after:
                top = q["top"].get(best["name"]) or [{}]
                lines.append(_row([f"{_label(q)}: {q['question']}", before, "" if after is None else after,
                                   top[0].get("matchedQuestion") or ""]))

    # Questions no setting found: the first place to look when a group scores low.
    missed = [q for q in questions if not any((rank or 0) > 0 for rank in q["firstRelevant"].values())]
    if missed:
        lines += ["", "## Not found by any setting", ""]
        lines += [f"- {_label(q)}: {q['question']}" for q in missed]
    return "\n".join(lines) + "\n"


def _plain(value: Any) -> str:
    """A number without a trailing .0: weights arrive as 0.0 and 0.9."""
    return str(int(value)) if isinstance(value, float) and value.is_integer() else str(value)


def _rounded(value: float) -> str:
    return f"{value:.3f}"


def _joined(values: list[Any]) -> str:
    return ", ".join(_plain(v) for v in values)


def _row(cells: list[Any]) -> str:
    return "| " + " | ".join(str(c) for c in cells) + " |"


def _label(question: dict[str, Any]) -> str:
    return f"[{question['group']}] {question['id']}" if question.get("group") else question["id"]

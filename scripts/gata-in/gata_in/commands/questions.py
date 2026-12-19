"""
gata-in questions preview

    gata-in questions preview --project 0195f0c2-... --per-kind 6
    gata-in questions preview --project "Peterbilt Trucks/Service Manuals" --profile-id 0196... --per-chunk 5 --out review-5.md

Previews hypothetical questions for a sample of a project's chunks and writes them to a Markdown
file for review. Nothing is stored in GATA. Each preview waits for the chat model, so a sample of
25 chunks takes as long as 25 model calls; a failed chunk is reported in the file and the others go on.
"""

from __future__ import annotations

from argparse import Namespace
from pathlib import Path
from typing import Any

from ..client import GataError, path
from ..registry import Arg, Context, command
from .common import non_negative_int, project_ref, resolve_project, uuid_arg

PREVIEW_TIMEOUT = 900  # seconds: one chat model call, which can be slow on a busy server

INSTRUCTIONS = ("For each question: is it answered by the passage? Can it be understood without the passage? "
                "Would a user ask it? Are the likely ones first?")


@command("questions", "preview", "Preview generated questions for a sample of a project's chunks",
         Arg("project", "project id, or Customer/Project", required=True, type=project_ref,
             aliases=("project-id",), picker="project", metavar="PROJECT"),
         Arg("per-kind", "chunks of each kind", default=6, type=non_negative_int),
         Arg("profile-id", "question profile (default: the project's)", type=uuid_arg),
         Arg("per-chunk", "questions per chunk (default: the profile's)", type=non_negative_int),
         Arg("out", "Markdown file to write", default="question-review.md", metavar="FILE"))
def preview(ctx: Context, args: Namespace) -> int:
    client = ctx.client()
    project_id, _ = resolve_project(client, args.project)
    sample = client.get(path("/api/v1/projects/{}/question-preview/sample", project_id,
                             query={"perKind": args.per_kind})) or []
    print(f"Previewing {len(sample)} chunks...")

    query = {"profileId": args.profile_id, "perChunk": args.per_chunk or None}
    previews: list[dict[str, Any] | str] = []
    for i, c in enumerate(sample, 1):
        print(f"[{i}/{len(sample)}] {c['kind']} {c['chunkId']}")
        try:
            previews.append(client.get(path("/api/v1/chunks/{}/question-preview", c["chunkId"], query=query),
                                       timeout=PREVIEW_TIMEOUT))
        except GataError as e:
            previews.append(str(e))

    text, avg_ms, avg_tokens = render_review(project_id, sample, previews)
    Path(args.out).write_text(text, encoding="utf-8", newline="\n")
    print(f"Wrote {args.out} (average {avg_ms} ms, {avg_tokens} output tokens per chunk)")
    return 0


def render_review(project_id: str, sample: list[dict[str, Any]],
                  previews: list[dict[str, Any] | str]) -> tuple[str, int, int]:
    """The review file, and the average duration and output tokens per chunk. A str preview is a failed request."""
    body: list[str] = []
    durations: list[int] = []
    tokens: list[int] = []
    failures = 0
    for i, (c, p) in enumerate(zip(sample, previews), 1):
        if isinstance(p, str):
            body += [f"## {i}. {c['kind']}: request failed", "", f"`{' '.join(p.split())}`", ""]
            failures += 1
            continue
        chunk, question_step, profile = p["chunk"], p["questionStep"], p["profile"]
        body += [
            f"## {i}. {chunk['kind']}: {chunk['document']}, pages {', '.join(chunk.get('pageLabels') or [])}",
            "",
            f"- Section: {_text(chunk.get('sectionPath'))}",
            f"- Chunk: `{chunk['chunkId']}`, {chunk['textTokens']} tokens",
            f"- Step 600: {'generates' if question_step['generates'] else 'skips'} ({_text(question_step.get('reason'))})",
            f"- Profile: {profile['name']} v{_text(profile.get('version'))}; model {p['model']}; prompt {p['promptVersion']}",
            f"- {p['durationMs']} ms; output tokens {_text(p.get('outputTokens'))}; "
            f"reasoning {p['reasoningChars']} chars; dropped {p['dropped']}",
            "",
            "<details><summary>Passage</summary>",
            "",
            "```",
            _text(chunk.get("header")),
            "",
            _text(chunk.get("text")),
            "```",
            "</details>",
            "",
        ]
        if p.get("error"):
            body.append(f"**Failed:** {p['error']}")
            failures += 1
        else:
            body += [f"{n}. [ ] {q}" for n, q in enumerate(p.get("questions") or [], 1)]
        body.append("")
        durations.append(p["durationMs"])
        if p.get("outputTokens"):
            tokens.append(p["outputTokens"])

    avg_ms, avg_tokens = _average(durations), _average(tokens)
    head = [
        f"# Question review, project {project_id}",
        "",
        f"Chunks: {len(sample)}; failures: {failures}; average {avg_ms} ms and {avg_tokens} output tokens per chunk.",
        "",
        INSTRUCTIONS,
        "",
    ]
    return "\n".join(head + body) + "\n", avg_ms, avg_tokens


def _text(value: Any) -> str:
    return "" if value is None else str(value)


def _average(values: list[int]) -> int:
    return round(sum(values) / len(values)) if values else 0

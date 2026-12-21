"""
gata-in questions preview | sample | export

    gata-in questions preview --project 0195f0c2-... --per-kind 6
    gata-in questions preview --project "Peterbilt Trucks/Service Manuals" --profile-id 0196... --per-chunk 5 --out review-5.md
    gata-in questions sample --project "Peterbilt Trucks/Service Manuals" --n 50 --seed 42
    gata-in questions export --document 0196a1b2-... --out-dir sets

preview writes the questions the chat model would write for a sample of chunks to a Markdown
file for review; nothing is stored in GATA. sample and export read questions step 600 already
stored, as evaluation sets that `gata-in search evaluate --set FILE` takes as they are, or as JSON.
"""

from __future__ import annotations

import argparse
import json
import re
import secrets
from argparse import Namespace
from pathlib import Path
from typing import Any

from ..client import GataError, path
from ..output import table, warn
from ..registry import Arg, Context, UsageError, command
from .common import (int_between, non_negative_int, project_ref, resolve_project, slug, uuid_arg,
                     whole_number)

PREVIEW_TIMEOUT = 900  # seconds: one chat model call, which can be slow on a busy server
READ_TIMEOUT = 300  # seconds: sample and export only read stored rows

INSTRUCTIONS = ("For each question: is it answered by the passage? Can it be understood without the passage? "
                "Would a user ask it? Are the likely ones first?")

# What GATA-IN takes (StoredQuestionService, EvaluationExport): checked here so a value the server
# would refuse is a usage error before any request.
MAX_SAMPLE = 1000
MAX_QUESTION_NO = 20
MAX_PAGE = 2000
MAX_PER_SET = 1000  # the most questions /search/evaluate takes in one set
KINDS = ("TEXT", "TABLE_DESCRIPTION", "TABLE_ROWS", "DRAWING", "FIGURE")
FORMATS = ("evaluation", "json")
NEXT_CURSOR = "Gata-Next-Cursor"
YAML = "application/yaml"
# Seeds the CLI picks stay below 2^53, as the server's do, so any JSON reader gets them back exactly.
SEED_BOUND = 1 << 53
# Each question of an evaluation set starts "- id:" (id is written first), at any indentation.
_SET_ITEM = re.compile(r"^\s*- id:", re.MULTILINE)
# The first file name under a question's documents, a double-quoted YAML string.
_SET_DOCUMENT = re.compile(r'^\s*documents:\s*\n\s*- "((?:[^"\\]|\\.)*)"', re.MULTILINE)


def kinds_arg(value: str) -> str:
    """argparse type for --kinds: chunk kinds, comma-separated, any case; normalized to upper case."""
    kinds = [k.strip().upper() for k in value.split(",") if k.strip()]
    unknown = [k for k in kinds if k not in KINDS]
    if not kinds or unknown:
        raise argparse.ArgumentTypeError(f"unknown kind {', '.join(unknown) or repr(value)}; "
                                         f"kinds are {', '.join(KINDS)}")
    return ",".join(dict.fromkeys(kinds))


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


# ---------------------------------------------------------------------------------------- sample

@command("questions", "sample", "Draw a reproducible sample of a project's stored questions as a test set",
         Arg("project", "project id, or Customer/Project", required=True, type=project_ref,
             aliases=("project-id",), picker="project", metavar="PROJECT"),
         Arg("n", "questions to draw", default=50, type=int_between(1, MAX_SAMPLE)),
         Arg("seed", "seed of the draw; the same seed draws the same sample (default: a new one, printed)",
             type=whole_number),
         Arg("kinds", f"chunk kinds, comma-separated ({', '.join(KINDS)}; default: all)", type=kinds_arg,
             metavar="KINDS"),
         Arg("max-question-no", "only questions numbered up to this (default: all)",
             type=int_between(1, MAX_QUESTION_NO)),
         Arg("all-per-chunk", "allow several questions of one chunk (default: one per chunk)", flag=True),
         Arg("document", "only these documents (default: every document of the project)", type=uuid_arg,
             many=True, aliases=("document-id",), metavar="DOCUMENT_ID"),
         Arg("format", "evaluation set (YAML) or JSON", default="evaluation", choices=FORMATS),
         Arg("out", "file to write (default: sample-<project>-s<seed>.yaml or .json)", metavar="FILE"))
def sample(ctx: Context, args: Namespace) -> int:
    client = ctx.client()
    project_id, label = resolve_project(client, args.project)
    # Picked here rather than by the server, so the file name and the message can name it either way.
    seed = args.seed if args.seed is not None else secrets.randbelow(SEED_BOUND)
    evaluation = args.format == "evaluation"
    query = {"n": args.n, "seed": seed, "kinds": args.kinds, "maxQuestionNo": args.max_question_no,
             "distinctChunks": False if args.all_per_chunk else None, "documentIds": args.document,
             "format": "evaluation" if evaluation else None}
    request = path("/api/v1/projects/{}/questions/sample", project_id, query=query)

    out = Path(args.out or sample_file_name(label, seed, evaluation))
    if evaluation:
        text = client.get_as(request, YAML, timeout=READ_TIMEOUT).text
        _write(out, text)
        returned = count_set_questions(text)
    else:
        result = client.get(request, timeout=READ_TIMEOUT)
        _write(out, json.dumps(result, ensure_ascii=False, indent=2) + "\n")
        returned = result["returned"]

    print(f"Wrote {out}: {returned} of {args.n} questions from {label}, seed {seed}")
    if args.seed is None:
        print(f"  The same sample again: --seed {seed}")
    if evaluation:
        print(f"  Score it: gata-in search evaluate --set {_quoted(out)}")
    if returned < args.n:
        warn(f"  The project has {returned} question(s) matching the filters, fewer than {args.n}")
    return 0


def sample_file_name(label: str, seed: int, evaluation: bool) -> str:
    """sample-<project>-s<seed>.yaml: the file says what to pass to draw it again."""
    project = slug(label.split("/", 1)[1] if "/" in label else label)
    return f"sample-{project}-s{seed}.{'yaml' if evaluation else 'json'}"


# ---------------------------------------------------------------------------------------- export

@command("questions", "export", "Write every stored question of a document, as evaluation sets or JSON",
         Arg("document", "document id", required=True, type=uuid_arg, aliases=("document-id",),
             metavar="DOCUMENT_ID"),
         Arg("run", "run of the document (default: its active run)", type=uuid_arg, aliases=("run-id",),
             metavar="RUN_ID"),
         Arg("format", "evaluation sets (YAML) or JSON", default="evaluation", choices=FORMATS),
         Arg("limit", f"questions per request; with evaluation also per file, at most {MAX_PER_SET} "
                      f"(default: {MAX_PER_SET} for evaluation, 500 for json)", type=int_between(1, MAX_PAGE)),
         Arg("out", "file to write; several evaluation files get -1, -2 before the extension "
                    "(default: questions-<document file name>.yaml or .json)", metavar="FILE"))
def export(ctx: Context, args: Namespace) -> int:
    evaluation = args.format == "evaluation"
    limit = args.limit or (MAX_PER_SET if evaluation else 500)
    if evaluation and limit > MAX_PER_SET:
        raise UsageError(f"--limit is at most {MAX_PER_SET} with --format evaluation: each page is one set, "
                         f"and /search/evaluate takes at most {MAX_PER_SET} questions in a set")
    client = ctx.client()

    summary = client.get(path("/api/v1/documents/{}/questions/summary", args.document,
                              query={"runId": args.run}), timeout=READ_TIMEOUT)
    print(render_summary(summary))
    if summary["questions"] == 0:
        print("Nothing to export: the run has no stored questions.")
        return 0

    # Every page names the summary's run, so the files hold what the summary describes even if
    # another run of the document becomes active while the export pages.
    run_id = summary["runId"]
    pages: list[Any] = []  # YAML text per page, or the page's JSON
    counts: list[int] = []
    file_name = None
    after = None
    while True:
        request = path("/api/v1/documents/{}/questions", args.document,
                       query={"runId": run_id, "after": after, "limit": limit,
                              "format": "evaluation" if evaluation else None})
        if evaluation:
            response = client.get_as(request, YAML, timeout=READ_TIMEOUT)
            pages.append(response.text)
            counts.append(count_set_questions(response.text))
            file_name = file_name or set_document_name(response.text)
            after = response.header(NEXT_CURSOR)
        else:
            page = client.get(request, timeout=READ_TIMEOUT)
            pages.append(page)
            counts.append(len(page["questions"]))
            if page["questions"] and file_name is None:
                file_name = page["questions"][0]["fileName"]
            after = page.get("next")
        print(f"  page {len(pages)}: {counts[-1]} questions")
        if not after:
            break

    out = Path(args.out or export_file_name(file_name or args.document, evaluation))
    if evaluation:
        files = numbered(out, len(pages))
        for file, text in zip(files, pages):
            _write(file, text)
    else:
        files = [out]
        questions = [q for page in pages for q in page["questions"]]
        document = {"documentId": args.document, "runId": run_id, "activeRun": summary["activeRun"],
                    "questions": questions}
        _write(out, json.dumps(document, ensure_ascii=False, indent=2) + "\n")

    total = sum(counts)
    for file, count in zip(files, counts if evaluation else [total]):
        print(f"Wrote {file}: {count} questions")
    if total != summary["questions"]:
        # The run is pinned, so only a refresh rewriting its question sets in place changes the count.
        warn(f"The summary counted {summary['questions']} questions but the pages held {total}: "
             f"questions of the run changed during the export; run it again")
        return 1
    return 0


def render_summary(summary: dict[str, Any]) -> str:
    active = "the active run" if summary["activeRun"] else "not the active run"
    lines = [
        f"Document {summary['documentId']}, run {summary['runId']} ({active})",
        f"  {summary['questions']} questions on {summary['chunksWithQuestions']} of {summary['chunks']} chunks; "
        f"{summary['failedSets']} chunk(s) with a failed question set",
        "",
        table(["Kind", "Chunks", "With questions", "Questions", "Failed"],
              [[kind, c["chunks"], c["chunksWithQuestions"], c["questions"], c["failedSets"]]
               for kind, c in summary["byKind"].items()]),
    ]
    models = summary.get("models") or []
    if len(models) > 1:
        lines += ["", "Written by more than one model or prompt version (a partial refresh?):",
                  table(["Model", "Prompt", "Chunks"], [[m["model"], m["promptVersion"], m["sets"]] for m in models])]
    elif models:
        lines.append(f"\nModel {models[0]['model']}, prompt {models[0]['promptVersion']}")
    return "\n".join(lines)


def export_file_name(name: str, evaluation: bool) -> str:
    stem = slug(Path(name).stem)
    return f"questions-{stem}.{'yaml' if evaluation else 'json'}"


def numbered(out: Path, count: int) -> list[Path]:
    """out itself for one file; out-1, out-2, ... before the extension for more."""
    if count == 1:
        return [out]
    return [out.with_name(f"{out.stem}-{i}{out.suffix}") for i in range(1, count + 1)]


def set_document_name(text: str) -> str | None:
    """The file name of an evaluation set's first question, for the default output name; None if none."""
    match = _SET_DOCUMENT.search(text)
    if not match:
        return None
    try:
        return json.loads(f'"{match.group(1)}"')  # a double-quoted YAML scalar escapes as JSON does
    except ValueError:
        return None


def count_set_questions(text: str) -> int:
    """Questions in an evaluation set as GATA writes it: each item begins with its id."""
    return len(_SET_ITEM.findall(text))


def _write(file: Path, text: str) -> None:
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(text, encoding="utf-8", newline="\n")


def _quoted(file: Path) -> str:
    text = str(file)
    return f'"{text}"' if " " in text else text


def _text(value: Any) -> str:
    return "" if value is None else str(value)


def _average(values: list[int]) -> int:
    return round(sum(values) / len(values)) if values else 0

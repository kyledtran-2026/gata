"""
gata-in llm replay

    gata-in llm replay --run 01a28250-... --server http://localhost:8789/v1
    gata-in llm replay --project 0193... --step 600 --server https://other/v1 --model qwen3-14b
    gata-in llm replay --project "Peterbilt Trucks/Service Manuals" --kind TRUNCATED --limit 20 --server ... --save-to replays

Sends recorded model failures to a chat server and model of your choice, and shows what each
returned next to how it originally failed: for trying another model on the failures before
switching to it, or checking that a fix to the server helps.

Each request is fetched from GATA as bytes and sent on unchanged (only "model" is replaced, by
GATA, when --model is given), so nothing here re-encodes the prompt, the schema or the sampling
settings. The GATA key is never sent to the target; --target-api-key (or GATA_TARGET_API_KEY) goes
to it as a Bearer token.

A result is OK when the target finished (finish_reason "stop") with content that parses as JSON and
has every top-level property the request's schema requires; otherwise TRUNCATED, INVALID_JSON,
MISSING_FIELDS, EMPTY, HTTP <status>, TIMEOUT or ERROR <reason>.
"""

from __future__ import annotations

import json
import os
import re
import socket
import time
from argparse import Namespace
from pathlib import Path
from typing import Any

from ..client import path, post_elsewhere
from ..output import paint, table
from ..registry import Arg, Context, UsageError, command
from .common import non_negative_int, project_ref, resolve_project, uuid_arg

KINDS = ("TRUNCATED", "INVALID_JSON", "NO_USABLE_ANSWER", "REJECTED", "TIMED_OUT")
ENV_TARGET_KEY = "GATA_TARGET_API_KEY"
_FENCE_START = re.compile(r"^```[a-zA-Z]*\s*")
_FENCE_END = re.compile(r"\s*```$")


@command("llm", "replay", "Send recorded model failures to a chat server and compare the results",
         Arg("run", "failures of this run", type=uuid_arg, aliases=("run-id",), picker="run", metavar="RUN_ID"),
         Arg("project", "failures of this project: id, or Customer/Project", type=project_ref,
             aliases=("project-id",), picker="project", metavar="PROJECT"),
         Arg("server", "target OpenAI-compatible base URL, for example http://localhost:8789/v1", required=True,
             metavar="URL"),
         Arg("model", "model to ask instead of the recorded one"),
         Arg("target-api-key", f"Bearer token for the target (default: {ENV_TARGET_KEY})", metavar="KEY"),
         Arg("step", "only failures of this step", type=non_negative_int),
         Arg("kind", "only failures of this kind", choices=KINDS, type=str.upper),
         Arg("limit", "at most this many failures", default=50, type=non_negative_int),
         Arg("timeout-seconds", "time the target has for each request", default=600, type=non_negative_int),
         Arg("save-to", "folder to keep each request and response in", metavar="DIR"))
def replay(ctx: Context, args: Namespace) -> int:
    if bool(args.run) == bool(args.project):
        raise UsageError("give either --run or --project")
    client = ctx.client()
    server = args.server.rstrip("/")
    target_key = args.target_api_key or os.environ.get(ENV_TARGET_KEY)
    target_headers = {"Content-Type": "application/json; charset=utf-8"}
    if target_key:
        target_headers["Authorization"] = f"Bearer {target_key}"
    save_to = Path(args.save_to) if args.save_to else None
    if save_to:
        save_to.mkdir(parents=True, exist_ok=True)

    filters = {"step": args.step, "kind": args.kind}
    if args.run:
        failures = client.get(path("/api/v1/runs/{}/llm-failures", args.run, query=filters)) or []
    else:
        project_id, _ = resolve_project(client, args.project)
        page = client.get(path("/api/v1/projects/{}/llm-failures", project_id, query={**filters, "limit": args.limit}))
        failures = page.get("failures") or []
    failures = failures[:args.limit]
    if not failures:
        print("No recorded failures match.")
        return 0
    print(f"Replaying {len(failures)} failures against {server}" + (f" with model {args.model}" if args.model else ""))

    rows = []
    ok = 0
    for i, f in enumerate(failures, 1):
        body = client.get_raw(path("/api/v1/runs/{}/llm-failures/{}/request", f["runId"], f["id"],
                                   query={"inlineImages": True, "model": args.model}))
        required = required_fields(body)
        started = time.monotonic()
        response: bytes | None = None
        try:
            status, response = post_elsewhere(f"{server}/chat/completions", body, target_headers, args.timeout_seconds)
            result, finish, tokens = classify(status, response, required)
        except socket.timeout:
            result, finish, tokens = "TIMEOUT", None, None
        except OSError as e:
            result, finish, tokens = f"ERROR {type(e).__name__}", None, None
        elapsed = round(time.monotonic() - started, 1)

        if save_to:
            (save_to / f"{f['id']}.request.json").write_bytes(body)
            if response is not None:
                (save_to / f"{f['id']}.response.json").write_bytes(response)

        ok += result == "OK"
        label = f.get("itemLabel") or ""
        print(f"[{i}/{len(failures)}] {f['kind']} -> {result}")
        rows.append([f["step"], label if len(label) <= 48 else label[:45] + "...", f["kind"], result, finish,
                     tokens, elapsed, f["id"]])

    print()
    print(table(["Step", "Item", "Was", "Now", "Finish", "Tokens", "Seconds", "Failure"], rows))
    color = "green" if ok == len(rows) else "yellow" if ok else "red"
    print(paint(color, f"{ok} of {len(rows)} succeeded on {server}" + (f" with {args.model}" if args.model else "")))
    return 0


def required_fields(request_body: bytes) -> list[str]:
    """The top-level properties the request's JSON schema requires; none without a schema."""
    try:
        request = json.loads(request_body)
        schema = request["response_format"]["json_schema"]["schema"]
        return list(schema.get("required") or [])
    except (ValueError, KeyError, TypeError, AttributeError):
        return []


def classify(status: int, body: bytes, required: list[str]) -> tuple[str, str | None, int | None]:
    """(result, finish_reason, completion tokens) for one answer from the target."""
    if not 200 <= status < 300:
        return f"HTTP {status}", None, None
    try:
        answer = json.loads(body)
        choice = answer["choices"][0]
    except (ValueError, KeyError, IndexError, TypeError):
        return "INVALID_JSON", None, None
    finish = choice.get("finish_reason")
    tokens = (answer.get("usage") or {}).get("completion_tokens")
    content = str((choice.get("message") or {}).get("content") or "").strip()
    if finish == "length":
        return "TRUNCATED", finish, tokens
    if not content:
        return "EMPTY", finish, tokens
    # Strip a markdown fence, as GATA does, before parsing.
    content = _FENCE_END.sub("", _FENCE_START.sub("", content))
    try:
        parsed = json.loads(content)
    except ValueError:
        return "INVALID_JSON", finish, tokens
    if not isinstance(parsed, dict) or any(name not in parsed for name in required):
        return "MISSING_FIELDS", finish, tokens
    return "OK", finish, tokens

"""
gata-in runs status | retrigger | refresh

    gata-in runs status 0193...
    gata-in runs retrigger 0193... 0193... --wait
    gata-in runs refresh 0193... --from-step 320 --mode FAILED --wait

retrigger continues a FAILED run from the step that failed, keeping the work already stored
(step 600 asks only for the question sets still missing). refresh re-runs a DONE or FAILED run from
--from-step with the document type's current step list. Runs the server refuses are reported and
skipped, so one bad id does not stop the rest; the exit code is 1 when any run was refused or failed.
"""

from __future__ import annotations

import json
from argparse import Namespace
from dataclasses import replace
from typing import Any

from ..client import ApiError, path
from ..output import paint, table, warn
from ..poll import describe_finished, step_text, wait_for_runs
from ..registry import Arg, Context, command
from .common import non_negative_int, uuid_arg

RUN_IDS = Arg("run-id", "run id", positional=True, many=True, type=uuid_arg, picker="run", metavar="RUN_ID")
WAIT = Arg("wait", "follow each run until it completes or fails", flag=True)
TIMEOUT = Arg("timeout-minutes", "give up waiting after this long", default=120, type=non_negative_int)
INTERVAL = Arg("interval-seconds", "time between status checks", default=10, type=non_negative_int)
MODES = ("FAILED", "STALE", "ALL")


# ---------------------------------------------------------------------------- status

@command("runs", "status", "Show a run's current step, error and step results",
         RUN_IDS,
         Arg("json", "print the server's JSON as it is", flag=True))
def status(ctx: Context, args: Namespace) -> int:
    for i, run_id in enumerate(args.run_id):
        s = ctx.client().get(path("/api/v1/runs/{}", run_id))
        if args.json:
            print(json.dumps(s, indent=2, ensure_ascii=False))
            continue
        if i:
            print()
        print(format_status(s))
    return 0


def format_status(s: dict[str, Any]) -> str:
    state = s.get("completeness") or s.get("stepStatus")
    color = {"FAILED": "red", "COMPLETE": "green", "COMPLETE_WITH_GAPS": "yellow"}.get(state, "cyan")
    lines = [
        paint("bold", f"{s.get('originalFilename')}  v{s.get('versionNo')} r{s.get('runNo')}  run {s.get('runId')}"),
        f"  Step:     {step_text(s)} {paint(color, s.get('stepStatus') or '')}"
        f"  (attempts {s.get('attempts')}{', active run' if s.get('active') else ''})",
    ]
    if s.get("completeness"):
        lines.append(f"  Result:   {paint(color, s['completeness'])} at {s.get('completedAt')}")
    if s.get("error"):
        lines.append(f"  Error:    {paint('red', s['error'])}")
    results = s.get("results") or []
    if results:
        lines.append("")
        lines.append(_indent(table(
            ["Step", "Status", "Items", "Failed", "Skipped", "Coverage", "Error"],
            [[f"{r['step']} {r.get('stepCode')}", r.get("status"), _items(r), r.get("itemsFailed"),
              r.get("itemsSkipped"), _coverage(r.get("coverage")), _short(r.get("error"))] for r in results])))
    return "\n".join(lines)


def _items(r: dict[str, Any]) -> str | None:
    return None if r.get("itemsTotal") is None else f"{r.get('itemsOk')}/{r['itemsTotal']}"


def _coverage(value: Any) -> str | None:
    return None if value is None else f"{float(value):.3f}"


def _short(text: str | None, width: int = 70) -> str | None:
    if not text:
        return None
    text = " ".join(text.split())
    return text if len(text) <= width else text[:width - 1] + "…"


def _indent(text: str) -> str:
    return "\n".join("  " + line for line in text.splitlines())


# ---------------------------------------------------------------------------- retrigger, refresh

@command("runs", "retrigger", "Continue FAILED runs from the step that failed",
         replace(RUN_IDS, picker="failed-run"), WAIT, TIMEOUT, INTERVAL)
def retrigger(ctx: Context, args: Namespace) -> int:
    return _request(ctx, args, "/api/v1/runs/{}/retrigger", None, "retriggered")


@command("runs", "refresh", "Re-run DONE or FAILED runs from a step",
         RUN_IDS,
         Arg("from-step", "first step to redo, for example 320 (tables and chunks) or 600 (questions)",
             required=True, type=non_negative_int),
         Arg("mode", "FAILED: only failed and missing model results; STALE: those from another model "
                     "or prompt version; ALL: every result", default="FAILED", choices=MODES, type=str.upper),
         WAIT, TIMEOUT, INTERVAL)
def refresh(ctx: Context, args: Namespace) -> int:
    query = {"fromStep": args.from_step, "mode": args.mode}
    return _request(ctx, args, "/api/v1/runs/{}/refresh", query, f"refreshed from step {args.from_step} ({args.mode})")


def _request(ctx: Context, args: Namespace, template: str, query: dict[str, Any] | None, done: str) -> int:
    client = ctx.client()
    started: dict[str, str] = {}
    refused = 0
    for run_id in args.run_id:
        try:
            s = client.post(path(template, run_id, query=query))
        except ApiError as e:
            warn(f"Run {run_id}: not {done.split()[0]}: {e.describe()}")
            refused += 1
            continue
        label = f"{s.get('originalFilename')} ({run_id})"
        print(f"{label}: {done}, now at step {step_text(s)} {s.get('stepStatus')}")
        started[run_id] = label

    if not args.wait or not started:
        return 1 if refused else 0

    print()
    outcomes = wait_for_runs(client, started, interval=args.interval_seconds, timeout_minutes=args.timeout_minutes,
                             on_finished=lambda o: print(describe_finished(o)))
    return 1 if refused or any(o.failed for o in outcomes) else 0

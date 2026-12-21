"""
gata-in pipeline fill-gaps | watch

    gata-in pipeline watch --project "Peterbilt Trucks/Service Manuals"
    gata-in pipeline fill-gaps --project 0193... --step 600
    gata-in pipeline fill-gaps --project "Peterbilt Trucks/Service Manuals" --step 320 --wait

Refreshes, in FAILED mode, only the active runs whose result for --step is PARTIAL or SKIPPED, so a
run with three failed chunks makes three model calls and the later steps rebuild what those change.
Which steps have gaps: GET /api/v1/pipeline/runs?state=COMPLETED_WITH_GAPS (gapSteps), or
GET /api/v1/metrics/coverage. Fix what caused the gaps first: the failed calls are in
GET /api/v1/runs/{runId}/llm-failures.
"""

from __future__ import annotations

import time
from argparse import Namespace
from datetime import datetime
from typing import Any

from ..client import path
from ..output import clear_screen, paint, seconds, table
from ..poll import Outcome, is_failed, step_text, wait_for_runs
from ..registry import Arg, Context, command
from .common import non_negative_int, project_ref, resolve_project

# Reasons a document is skipped that only mean it has nothing to fill; any other reason is shown.
EXPECTED_SKIPS = ("no gap to fill", "no result for step")


@command("pipeline", "fill-gaps", "Redo the failed items one step left in a project's completed runs",
         Arg("project", "project id, or Customer/Project", required=True, type=project_ref,
             aliases=("project-id",), picker="project", metavar="PROJECT"),
         Arg("step", "step whose gaps to fill, for example 300, 320, 500, 600", required=True,
             type=non_negative_int),
         Arg("wait", "wait for the refreshed runs and show each one's new result for the step", flag=True),
         Arg("timeout-minutes", "give up waiting after this long", default=240, type=non_negative_int),
         Arg("interval-seconds", "time between status checks", default=15, type=non_negative_int))
def fill_gaps(ctx: Context, args: Namespace) -> int:
    client = ctx.client()
    project_id, label = resolve_project(client, args.project)
    r = client.post(path("/api/v1/projects/{}/refresh", project_id,
                         query={"fromStep": args.step, "mode": "FAILED", "onlyGaps": True}))
    requested, skipped = r.get("requested") or [], r.get("skipped") or []

    print(paint("cyan", f"{label}, step {args.step}: {len(requested)} of {r.get('documents')} documents "
                        f"have a gap and were refreshed"))
    if requested:
        print(table(["Document", "Run"], [[x["document"], x["runId"]] for x in requested]))
    refused = [x for x in skipped if not any(reason in x.get("reason", "") for reason in EXPECTED_SKIPS)]
    if refused:
        print()
        print(paint("yellow", "Not refreshed:"))
        print(table(["Document", "Reason"], [[x["document"], x["reason"]] for x in refused]))

    if not args.wait or not requested:
        return 0

    print()
    runs = {x["runId"]: x["document"] for x in requested}
    outcomes = wait_for_runs(client, runs, interval=args.interval_seconds, timeout_minutes=args.timeout_minutes,
                             on_finished=lambda o: print(step_result(o, args.step)),
                             show_steps=len(runs) <= 10)
    failed = sum(o.failed for o in outcomes)
    gaps = sum(1 for o in outcomes if not o.failed and _result(o.status, args.step).get("status") != "DONE")
    print()
    print(f"{len(outcomes)} finished: {len(outcomes) - failed - gaps} filled, {gaps} still with a gap at step "
          f"{args.step}, {failed} failed")
    return 1 if failed else 0


def step_result(outcome: Outcome, step: int) -> str:
    """What fill-gaps prints per run: the run's completeness and its new result for the step."""
    s = outcome.status
    if s is None:
        return paint("red", f"{outcome.label}: could not be read: {outcome.error}")
    if is_failed(s):
        return paint("red", f"{outcome.label}: FAILED at step {step_text(s)}: {s.get('error')}")
    res = _result(s, step)
    color = "green" if res.get("status") == "DONE" else "yellow"
    coverage = res.get("coverage")
    coverage_text = "" if coverage is None else f", coverage {float(coverage):.3f}"
    error = f": {res['error']}" if res.get("error") and res.get("status") != "DONE" else ""
    return paint(color, f"{outcome.label}: {s.get('completeness')}, step {step} {res.get('status')}"
                        f"{coverage_text}{error}")


def _result(status: dict[str, Any] | None, step: int) -> dict[str, Any]:
    return next((r for r in (status or {}).get("results") or [] if r.get("step") == step), {})


# ---------------------------------------------------------------------------- watch

@command("pipeline", "watch", "Show the pipeline summary and the step attempts running now, refreshed",
         Arg("project", "only this project: id, or Customer/Project", type=project_ref,
             aliases=("project-id",), picker="project", metavar="PROJECT"),
         Arg("interval-seconds", "time between refreshes", default=5, type=non_negative_int),
         Arg("once", "print once and exit", flag=True))
def watch(ctx: Context, args: Namespace) -> int:
    """
    A lease shown in red has run out: the worker holding the run stopped heartbeating, and another
    instance takes the run over on its next poll. "Silent" is the time since an item last finished,
    for steps that report item progress.
    """
    client = ctx.client()
    project_id = resolve_project(client, args.project)[0] if args.project else None
    query = {"projectId": project_id}
    while True:
        summary = client.get(path("/api/v1/pipeline/summary", query=query))
        active = client.get(path("/api/v1/pipeline/active", query=query))
        if not args.once:
            clear_screen()
        print(render_watch(summary, active))
        if args.once:
            return 0
        time.sleep(args.interval_seconds)


def render_watch(summary: dict[str, Any], active: list[dict[str, Any]]) -> str:
    at = datetime.fromisoformat(summary["at"].replace("Z", "+00:00")).astimezone()
    states = "  ".join(f"{name}={count}" for name, count in (summary.get("states") or {}).items())
    out = [paint("cyan", f"{at:%H:%M:%S}  total={summary.get('total')}  {states}")]
    gaps = (summary.get("states") or {}).get("COMPLETED_WITH_GAPS", 0)
    if gaps:
        out.append(paint("yellow", f"{gaps} completed with gaps: gata-in pipeline fill-gaps fills them; "
                                   f"GET /api/v1/pipeline/runs?state=COMPLETED_WITH_GAPS shows their gapSteps"))

    steps = summary.get("steps") or []
    if steps:
        out += ["", table(["Step", "Running", "Queued", "RetryWait", "Held", "Failed"],
                          [[f"{s['step']} {s['stepCode']}", f"{s['running']}/{s['limit']}", s["queued"],
                            s["retryWait"], s["held"], s["failed"]] for s in steps])]

    out.append("")
    if not active:
        out.append("No step attempts running.")
        return "\n".join(out)
    rows = []
    for a in active:
        items = None if a.get("itemsTotal") is None else f"{a['itemsDone']}/{a['itemsTotal']} ({a['percent']:g}%)"
        lease = seconds(a.get("leaseExpiresInSeconds"))
        rows.append([a["document"], f"{a['step']} {a['stepCode']}", a["attempt"], seconds(a.get("elapsedSeconds")),
                     items, seconds(a.get("remainingSeconds")), seconds(a.get("sinceLastItemSeconds")),
                     "EXPIRED " + lease if a.get("leaseExpired") else lease, a.get("workerId")])
    out.append(table(["Document", "Step", "Try", "Elapsed", "Items", "Left", "Silent", "Lease", "Worker"], rows))
    for a in active:
        if a.get("leaseExpired"):
            out.append(paint("red", f"Lease expired: {a['document']} step {a['step']} on {a.get('workerId') or ''}"))
    return "\n".join(out)

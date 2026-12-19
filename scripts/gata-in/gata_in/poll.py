"""
Following runs until they finish: the loop retrigger, refresh and fill-gaps all share.

A run is finished when it FAILED, or when it completed (step 1000 DONE; GET /runs/{id} then has
`completeness` COMPLETE or COMPLETE_WITH_GAPS). A refresh or retrigger clears completed_at in the
same statement that puts the run back to PENDING, so a run cannot look completed from before it
was requested.

The server going away for a moment (a restart during a long refresh) does not end the wait: an
unreachable server is reported once and polling goes on until the deadline. An API error for one
run (404 after it was deleted) ends that run's wait as failed, without stopping the others.
"""

from __future__ import annotations

import time
from dataclasses import dataclass
from datetime import datetime
from typing import Any, Callable, Mapping

from .client import ApiError, GataClient, GataError, UnreachableError, path
from .output import paint, warn

LAST_STEP = 1000  # Steps.COMPLETED, gata_last_step()


class WaitTimedOut(GataError):
    """The deadline passed with runs still going; they keep running on the server."""


@dataclass(frozen=True)
class Outcome:
    run_id: str
    label: str
    status: dict[str, Any] | None  # the last GET /runs/{id}; None when it could not be read
    error: str | None = None  # why the wait ended without a status

    @property
    def failed(self) -> bool:
        return self.status is None or self.status.get("stepStatus") == "FAILED"


def is_failed(status: Mapping[str, Any]) -> bool:
    return status.get("stepStatus") == "FAILED"


def is_completed(status: Mapping[str, Any]) -> bool:
    return status.get("completeness") is not None or (
        status.get("currentStep") == LAST_STEP and status.get("stepStatus") == "DONE")


def step_text(status: Mapping[str, Any]) -> str:
    return f"{status.get('currentStep')} {status.get('currentStepCode')}"


def wait_for_runs(client: GataClient, runs: Mapping[str, str], *, interval: float, timeout_minutes: float,
                  on_finished: Callable[[Outcome], None], show_steps: bool = True,
                  sleep: Callable[[float], None] = time.sleep,
                  clock: Callable[[], float] = time.monotonic) -> list[Outcome]:
    """
    Polls GET /runs/{id} for each of `runs` (run id -> label shown in messages) until every one
    has finished, calling on_finished as each does. With show_steps, prints a line each time a
    run's step or status changes, and only then, so a two-hour step 600 is one line, not seven
    hundred. Returns the outcomes in the order the runs finished; raises WaitTimedOut at the deadline.
    """
    deadline = clock() + timeout_minutes * 60
    pending = dict(runs)
    last_seen: dict[str, str] = {}
    outcomes: list[Outcome] = []
    unreachable = False

    while pending:
        if clock() > deadline:
            raise WaitTimedOut(f"Timed out after {timeout_minutes:g} min; still running on the server: "
                               + ", ".join(f"{label} ({rid})" for rid, label in pending.items()))
        sleep(interval)
        for run_id, label in list(pending.items()):
            try:
                status = client.get(path("/api/v1/runs/{}", run_id))
            except UnreachableError as e:
                if not unreachable:
                    warn(f"{_now()}  {e}; still waiting")
                    unreachable = True
                break  # no point asking about the other runs this round
            except ApiError as e:
                outcome = Outcome(run_id, label, None, e.describe())
                outcomes.append(outcome)
                del pending[run_id]
                on_finished(outcome)
                continue
            if unreachable:
                print(f"{_now()}  {client.base_url} answers again")
                unreachable = False

            seen = f"{step_text(status)} {status.get('stepStatus')}"
            if show_steps and last_seen.get(run_id) != seen:
                print(f"{_now()}  {label}: step {seen}")
            last_seen[run_id] = seen

            if is_failed(status) or is_completed(status):
                outcome = Outcome(run_id, label, status)
                outcomes.append(outcome)
                del pending[run_id]
                on_finished(outcome)
    return outcomes


def describe_finished(outcome: Outcome) -> str:
    """One line per finished run, colored: what retrigger and refresh print."""
    s = outcome.status
    if s is None:
        return paint("red", f"{outcome.label}: could not be read: {outcome.error}")
    if is_failed(s):
        return paint("red", f"{outcome.label}: FAILED at step {step_text(s)}: {s.get('error')}")
    completeness = s.get("completeness") or "COMPLETE"
    gaps = [f"{r['step']} {r['status']}" for r in s.get("results") or [] if r.get("status") in ("PARTIAL", "SKIPPED")]
    if gaps:
        return paint("yellow", f"{outcome.label}: {completeness} (gaps: {', '.join(gaps)})")
    return paint("green", f"{outcome.label}: {completeness}")


def _now() -> str:
    return datetime.now().strftime("%H:%M:%S")

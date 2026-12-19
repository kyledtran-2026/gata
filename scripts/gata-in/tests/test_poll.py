import contextlib
import io
import unittest

from gata_in.client import ApiError, UnreachableError
from gata_in.poll import WaitTimedOut, describe_finished, is_completed, wait_for_runs


def run(step, status, completeness=None, error=None, results=()):
    return {"runId": "r", "currentStep": step, "currentStepCode": f"code{step}", "stepStatus": status,
            "completeness": completeness, "error": error, "results": list(results)}


class ScriptedClient:
    """Answers GET /api/v1/runs/{id} from a list per run; the last answer repeats."""

    base_url = "http://fake"

    def __init__(self, answers):
        self.answers = {k: list(v) for k, v in answers.items()}
        self.calls = 0

    def get(self, request_path):
        self.calls += 1
        run_id = request_path.rsplit("/", 1)[1]
        queue = self.answers[run_id]
        answer = queue.pop(0) if len(queue) > 1 else queue[0]
        if isinstance(answer, Exception):
            raise answer
        return answer


class Clock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


def wait(client, runs, timeout_minutes=60, interval=10):
    clock, finished, out = Clock(), [], io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
        outcomes = wait_for_runs(client, runs, interval=interval, timeout_minutes=timeout_minutes,
                                 on_finished=finished.append, sleep=clock.sleep, clock=clock)
    return outcomes, finished, out.getvalue()


class WaitTest(unittest.TestCase):

    def test_completed_and_failed_runs_finish_in_order(self):
        client = ScriptedClient({
            "a": [run(600, "RUNNING"), run(600, "RUNNING"), run(1000, "DONE", "COMPLETE")],
            "b": [run(320, "RUNNING"), run(320, "FAILED", error="boom")],
        })
        outcomes, finished, out = wait(client, {"a": "doc-a", "b": "doc-b"})
        self.assertEqual(["b", "a"], [o.run_id for o in outcomes])
        self.assertEqual(outcomes, finished)
        self.assertTrue(outcomes[0].failed)
        self.assertFalse(outcomes[1].failed)
        # Step changes only: doc-a's second RUNNING poll at 600 prints nothing.
        self.assertEqual(1, out.count("doc-a: step 600 code600 RUNNING"))

    def test_timeout_names_the_runs_still_going(self):
        client = ScriptedClient({"a": [run(600, "RUNNING")]})
        with self.assertRaises(WaitTimedOut) as e:
            wait(client, {"a": "doc-a"}, timeout_minutes=1)
        self.assertIn("doc-a (a)", str(e.exception))

    def test_unreachable_server_is_waited_out(self):
        client = ScriptedClient({"a": [UnreachableError("down"), UnreachableError("down"),
                                       run(1000, "DONE", "COMPLETE")]})
        outcomes, _, out = wait(client, {"a": "doc-a"})
        self.assertFalse(outcomes[0].failed)
        self.assertEqual(1, out.count("still waiting"), "reported once, not every poll")
        self.assertIn("answers again", out)

    def test_api_error_ends_that_run_only(self):
        client = ScriptedClient({
            "a": [ApiError("GET", "/api/v1/runs/a", 404, '{"status":404,"title":"Not Found","detail":"gone"}')],
            "b": [run(1000, "DONE", "COMPLETE")],
        })
        outcomes, _, _ = wait(client, {"a": "doc-a", "b": "doc-b"})
        by_id = {o.run_id: o for o in outcomes}
        self.assertTrue(by_id["a"].failed)
        self.assertEqual("404 Not Found: gone", by_id["a"].error)
        self.assertFalse(by_id["b"].failed)


class RulesTest(unittest.TestCase):

    def test_completed(self):
        self.assertTrue(is_completed(run(1000, "DONE", "COMPLETE_WITH_GAPS")))
        self.assertTrue(is_completed(run(1000, "DONE")))
        self.assertFalse(is_completed(run(1000, "PENDING")))
        self.assertFalse(is_completed(run(700, "DONE")))

    def test_describe_finished_lists_gaps(self):
        from gata_in.poll import Outcome
        s = run(1000, "DONE", "COMPLETE_WITH_GAPS",
                results=[{"step": 320, "status": "DONE"}, {"step": 600, "status": "PARTIAL"}])
        self.assertEqual("doc: COMPLETE_WITH_GAPS (gaps: 600 PARTIAL)", describe_finished(Outcome("r", "doc", s)))


if __name__ == "__main__":
    unittest.main()

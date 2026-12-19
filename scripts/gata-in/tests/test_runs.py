import unittest

from tests.fake_gata import FakeGata
from tests.test_main import run as cli

A = "01a28250-7a95-7b6d-b1af-d3f46c112f36"
B = "01a28250-7a95-7b6d-b1af-d3f46c112f37"


def status(run_id, step, step_status, completeness=None, error=None, results=()):
    return {"runId": run_id, "originalFilename": f"{run_id[-2:]}.pdf", "versionNo": 1, "runNo": 2,
            "currentStep": step, "currentStepCode": f"code{step}", "stepStatus": step_status, "attempts": 0,
            "error": error, "active": True, "completedAt": None, "completeness": completeness,
            "steps": [], "results": list(results)}


class RunsTest(unittest.TestCase):

    def setUp(self):
        self.gata = FakeGata().__enter__()
        self.base = ["--base-url", self.gata.url, "--api-key", "k"]

    def tearDown(self):
        self.gata.__exit__(None, None, None)

    def test_status_shows_results(self):
        self.gata.route("GET", f"/api/v1/runs/{A}", status(A, 1000, "DONE", "COMPLETE_WITH_GAPS", results=[
            {"step": 600, "stepCode": "questions", "status": "PARTIAL", "itemsTotal": 40, "itemsOk": 37,
             "itemsFailed": 3, "itemsSkipped": 0, "coverage": 0.925, "error": "cut off"}]))
        code, out, _ = cli(["runs", "status", A, *self.base])
        self.assertEqual(0, code)
        self.assertIn("COMPLETE_WITH_GAPS", out)
        self.assertIn("37/40", out)
        self.assertIn("0.925", out)

    def test_retrigger_with_wait(self):
        self.gata.route("POST", f"/api/v1/runs/{A}/retrigger", (202, status(A, 600, "PENDING")))
        self.gata.route("GET", f"/api/v1/runs/{A}", status(A, 600, "RUNNING"),
                        status(A, 1000, "DONE", "COMPLETE"))
        code, out, _ = cli(["runs", "retrigger", A, "--wait", "--interval-seconds", "0", *self.base])
        self.assertEqual(0, code, out)
        self.assertIn("retriggered, now at step 600 code600 PENDING", out)
        self.assertIn(f"36.pdf ({A}): COMPLETE", out)

    def test_refused_run_is_reported_and_the_others_go_on(self):
        self.gata.route("POST", f"/api/v1/runs/{A}/retrigger",
                        (409, {"status": 409, "title": "Conflict", "detail": f"Run {A} is DONE"}))
        self.gata.route("POST", f"/api/v1/runs/{B}/retrigger", (202, status(B, 600, "PENDING")))
        code, out, err = cli(["runs", "retrigger", A, B, *self.base])
        self.assertEqual(1, code)
        self.assertIn(f"Run {A}: not retriggered: 409 Conflict: Run {A} is DONE", err)
        self.assertIn("37.pdf", out)

    def test_refresh_sends_step_and_mode_and_reports_a_failure(self):
        self.gata.route("POST", f"/api/v1/runs/{A}/refresh?fromStep=320&mode=STALE", (202, status(A, 320, "PENDING")))
        self.gata.route("GET", f"/api/v1/runs/{A}", status(A, 400, "FAILED", error="no chunks"))
        code, out, _ = cli(["runs", "refresh", A, "--from-step", "320", "--mode", "stale", "--wait",
                            "--interval-seconds", "0", *self.base])
        self.assertEqual(1, code)
        self.assertIn("FAILED at step 400 code400: no chunks", out)

    def test_refresh_needs_a_step(self):
        code, _, err = cli(["runs", "refresh", A, *self.base])
        self.assertEqual(2, code)
        self.assertIn("--from-step", err)

    def test_bad_run_id_is_a_usage_error(self):
        code, _, err = cli(["runs", "status", "not-a-uuid", *self.base])
        self.assertEqual(2, code)
        self.assertIn("not a UUID", err)


if __name__ == "__main__":
    unittest.main()

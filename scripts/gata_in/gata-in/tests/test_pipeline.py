import unittest

from tests.fake_gata import FakeGata
from tests.test_main import run as cli
from tests.test_runs import A, B, status

P = "0195f0c2-0000-7000-8000-000000000001"
REFRESH = f"/api/v1/projects/{P}/refresh?fromStep=600&mode=FAILED&onlyGaps=true"


def refresh_answer(requested, skipped=()):
    return (202, {"projectId": P, "fromStep": 600, "mode": "FAILED", "onlyGaps": True, "documents": 5,
                  "requested": list(requested), "skipped": list(skipped)})


def result(step, res_status, coverage, error=None):
    return {"step": step, "stepCode": "questions", "status": res_status, "itemsTotal": 10, "itemsOk": 10,
            "itemsFailed": 0, "itemsSkipped": 0, "coverage": coverage, "error": error}


class FillGapsTest(unittest.TestCase):

    def setUp(self):
        self.gata = FakeGata().__enter__()
        self.base = ["--base-url", self.gata.url, "--api-key", "k"]

    def tearDown(self):
        self.gata.__exit__(None, None, None)

    def test_lists_requested_and_only_unexpected_skips(self):
        self.gata.route("POST", REFRESH, refresh_answer(
            [{"runId": A, "documentId": "d1", "document": "a.pdf"}],
            [{"documentId": "d2", "document": "b.pdf", "runId": B, "reason": "step 600 is DONE; no gap to fill"},
             {"documentId": "d3", "document": "c.pdf", "runId": None, "reason": "no result for step 600; ..."},
             {"documentId": "d4", "document": "d.pdf", "runId": B, "reason": f"Run {B} is RUNNING; only DONE..."}]))
        code, out, _ = cli(["pipeline", "fill-gaps", "--project-id", P, "--step", "600", *self.base])
        self.assertEqual(0, code)
        self.assertIn("1 of 5 documents have a gap", out)
        self.assertIn("a.pdf", out)
        self.assertIn("d.pdf", out)
        self.assertNotIn("b.pdf", out)
        self.assertNotIn("c.pdf", out)

    def test_wait_prints_each_runs_new_result(self):
        self.gata.route("POST", REFRESH, refresh_answer([
            {"runId": A, "documentId": "d1", "document": "a.pdf"},
            {"runId": B, "documentId": "d2", "document": "b.pdf"}]))
        self.gata.route("GET", f"/api/v1/runs/{A}", status(A, 1000, "DONE", "COMPLETE", results=[result(600, "DONE", 1)]))
        self.gata.route("GET", f"/api/v1/runs/{B}", status(B, 1000, "DONE", "COMPLETE_WITH_GAPS",
                                                          results=[result(600, "PARTIAL", 0.9, "cut off")]))
        code, out, _ = cli(["pipeline", "fill-gaps", "--project", P, "--step", "600", "--wait",
                            "--interval-seconds", "0", *self.base])
        self.assertEqual(0, code, out)
        self.assertIn("a.pdf: COMPLETE, step 600 DONE, coverage 1.000", out)
        self.assertIn("b.pdf: COMPLETE_WITH_GAPS, step 600 PARTIAL, coverage 0.900: cut off", out)
        self.assertIn("2 finished: 1 filled, 1 still with a gap at step 600, 0 failed", out)

    def test_project_by_name(self):
        self.gata.route("GET", "/api/v1/customers?name=peterbilt+trucks", [{"id": "c1", "name": "Peterbilt Trucks"}])
        self.gata.route("GET", "/api/v1/customers/c1/projects?name=Service+Manuals", [{"id": P, "name": "Service Manuals"}])
        self.gata.route("POST", REFRESH, refresh_answer([]))
        code, out, _ = cli(["pipeline", "fill-gaps", "--project", "peterbilt trucks/Service Manuals", "--step", "600", *self.base])
        self.assertEqual(0, code, out)
        self.assertIn("Peterbilt Trucks/Service Manuals, step 600: 0 of 5", out)

    def test_unknown_project_name(self):
        self.gata.route("GET", "/api/v1/customers?name=Nobody", [])
        code, _, err = cli(["pipeline", "fill-gaps", "--project", "Nobody/X", "--step", "600", *self.base])
        self.assertEqual(1, code)
        self.assertIn("No customer named 'Nobody'", err)

    def test_project_must_be_uuid_or_name(self):
        code, _, err = cli(["pipeline", "fill-gaps", "--project", "Peterbilt", "--step", "600", *self.base])
        self.assertEqual(2, code)
        self.assertIn("neither a project UUID nor Customer/Project", err)


if __name__ == "__main__":
    unittest.main()

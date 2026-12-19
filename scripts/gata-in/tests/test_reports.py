"""The renderers of pipeline watch, questions preview and search evaluate, on fixture JSON."""

import tempfile
import unittest
from datetime import datetime
from pathlib import Path

from gata_in.commands.pipeline import render_watch
from gata_in.commands.questions import render_review
from gata_in.commands.search import render_report
from tests.fake_gata import FakeGata
from tests.test_main import run as cli

SUMMARY = {
    "at": "2026-12-18T15:04:05Z", "total": 7,
    "states": {"RUNNING": 2, "COMPLETED": 4, "COMPLETED_WITH_GAPS": 1},
    "steps": [{"step": 600, "stepCode": "generate_questions", "running": 2, "limit": 2, "queued": 3,
               "retryWait": 0, "held": 0, "failed": 1}],
}
ACTIVE = [
    {"document": "a.pdf", "step": 600, "stepCode": "generate_questions", "attempt": 1, "elapsedSeconds": 125,
     "itemsDone": 10, "itemsTotal": 40, "percent": 25.0, "remainingSeconds": 375, "sinceLastItemSeconds": 4,
     "leaseExpiresInSeconds": 50, "leaseExpired": False, "workerId": "w1"},
    {"document": "b.pdf", "step": 300, "stepCode": "describe_images", "attempt": 2, "elapsedSeconds": 4000,
     "itemsDone": None, "itemsTotal": None, "percent": None, "remainingSeconds": None, "sinceLastItemSeconds": None,
     "leaseExpiresInSeconds": -30, "leaseExpired": True, "workerId": "w2"},
]


class WatchTest(unittest.TestCase):

    def test_render(self):
        text = render_watch(SUMMARY, ACTIVE)
        self.assertIn("total=7  RUNNING=2  COMPLETED=4  COMPLETED_WITH_GAPS=1", text)
        self.assertIn("1 completed with gaps", text)
        self.assertIn("600 generate_questions 2/2          3", text)
        self.assertIn("10/40 (25%)", text)
        self.assertIn("EXPIRED -0m30s", text)
        self.assertIn("Lease expired: b.pdf step 300 on w2", text)

    def test_idle(self):
        text = render_watch({"at": "2026-12-18T15:04:05Z", "total": 0, "states": {}, "steps": []}, [])
        self.assertTrue(text.endswith("No step attempts running."))

    def test_once_with_project_filter(self):
        with FakeGata() as gata:
            p = "0195f0c2-0000-7000-8000-000000000001"
            gata.route("GET", f"/api/v1/pipeline/summary?projectId={p}", SUMMARY)
            gata.route("GET", f"/api/v1/pipeline/active?projectId={p}", ACTIVE)
            code, out, _ = cli(["pipeline", "watch", "--project", p, "--once",
                                "--base-url", gata.url, "--api-key", "k"])
        self.assertEqual(0, code, out)
        self.assertIn("a.pdf", out)


def preview(kind, error=None):
    return {
        "chunk": {"kind": kind, "document": "m.pdf", "pageLabels": ["3", "4"], "sectionPath": "2 > 2.1",
                  "chunkId": "ch1", "textTokens": 210, "header": "Pump", "text": "Torque 25 Nm."},
        "questionStep": {"generates": True, "reason": "TEXT chunk"},
        "profile": {"name": "technician", "version": 2},
        "model": "qwen3", "promptVersion": "q7", "durationMs": 1000, "outputTokens": 300, "reasoningChars": 0,
        "dropped": 0, "error": error, "questions": [] if error else ["What torque?", "Which bolts?"],
    }


class ReviewTest(unittest.TestCase):

    def test_render(self):
        sample = [{"kind": "TEXT", "chunkId": "ch1"}, {"kind": "TABLE_ROWS", "chunkId": "ch2"},
                  {"kind": "FIGURE", "chunkId": "ch3"}]
        text, avg_ms, avg_tokens = render_review(
            "p1", sample, [preview("TEXT"), "GET /x: 504 Gateway Timeout", preview("FIGURE", "cut off")])
        self.assertEqual((1000, 300), (avg_ms, avg_tokens))
        self.assertIn("Chunks: 3; failures: 2; average 1000 ms and 300 output tokens per chunk.", text)
        self.assertIn("## 1. TEXT: m.pdf, pages 3, 4", text)
        self.assertIn("1. [ ] What torque?\n2. [ ] Which bolts?", text)
        self.assertIn("## 2. TABLE_ROWS: request failed\n\n`GET /x: 504 Gateway Timeout`", text)
        self.assertIn("**Failed:** cut off", text)

    def test_command_writes_the_file(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            p = "0195f0c2-0000-7000-8000-000000000001"
            gata.route("GET", f"/api/v1/projects/{p}/question-preview/sample?perKind=1",
                       [{"kind": "TEXT", "chunkId": "ch1"}])
            gata.route("GET", "/api/v1/chunks/ch1/question-preview?perChunk=3", preview("TEXT"))
            out_file = Path(d, "r.md")
            code, out, _ = cli(["questions", "preview", "--project", p, "--per-kind", "1", "--per-chunk", "3",
                                "--out", str(out_file), "--base-url", gata.url, "--api-key", "k"])
            self.assertEqual(0, code, out)
            self.assertIn("What torque?", out_file.read_text(encoding="utf-8"))


def setting(name, mode, weight, mrr, hit5):
    return {"setting": {"name": name, "mode": mode, "questionWeight": weight},
            "scores": {"hitRate": {"@1": hit5 / 2, "@5": hit5}, "mrr": mrr, "missed": 1}}


REPORT = {
    "context": {"k": 10, "rrfK": 60, "questionWeights": [0.0, 0.9], "maxQuestions": [5],
                "space": {"name": "qwen3-emb", "fingerprint": "abcdef0123456789"}, "chunkerVersions": [7]},
    "tookMs": 12345,
    "summary": [setting("HYBRID w0", "HYBRID", 0.0, 0.5, 0.6), setting("HYBRID w0.9", "HYBRID", 0.9, 0.7, 0.8)],
    "groups": [{"group": "torque", "questions": 2,
                "summary": [setting("HYBRID w0", "HYBRID", 0.0, 0.4, 0.5), setting("HYBRID w0.9", "HYBRID", 0.9, 0.9, 1.0)]}],
    "questions": [
        {"id": "q1", "group": "torque", "question": "Reservoir bolt torque?",
         "firstRelevant": {"HYBRID w0": 4, "HYBRID w0.9": 1},
         "top": {"HYBRID w0.9": [{"matchedQuestion": "What torque for the reservoir bolts?"}]}},
        {"id": "q2", "group": None, "question": "Pump part number?",
         "firstRelevant": {"HYBRID w0": 0, "HYBRID w0.9": 0}, "top": {}},
    ],
}


class EvaluationTest(unittest.TestCase):

    def test_render(self):
        text = render_report(REPORT, "peterbilt", datetime(2026, 12, 18, 15, 4))
        self.assertIn("- Question weights: 0, 0.9; maxQuestions: 5", text)
        self.assertIn("- Space: qwen3-emb (abcdef012345)", text)
        self.assertIn("- Took: 12.3 s", text)
        lines = text.splitlines()
        first = lines.index("| Setting | Hit @1 | Hit @5 | MRR | vs w0 | Missed |")
        self.assertEqual("| HYBRID w0.9 | 0.400 | 0.800 | 0.700 | +0.200 | 1 |", lines[first + 2])
        self.assertIn("| HYBRID w0.9 | 1.000 / 0.900 |", text)
        self.assertIn("| [torque] q1: Reservoir bolt torque? | 4 | 1 | What torque for the reservoir bolts? |", text)
        self.assertIn("## Not found by any setting\n\n- q2: Pump part number?", text)

    def test_command_writes_both_files(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("POST", "/api/v1/search/evaluate", REPORT)
            set_file = Path(d, "peterbilt.yaml")
            set_file.write_text("questions: []\n", encoding="utf-8")
            code, out, _ = cli(["search", "evaluate", "--set", str(set_file), "--out-dir", str(Path(d, "ev")),
                                "--base-url", gata.url, "--api-key", "k"])
            self.assertEqual(0, code, out)
            written = sorted(p.suffix for p in Path(d, "ev").iterdir())
            self.assertEqual([".json", ".md"], written)
            self.assertEqual(b"questions: []\n", gata.requests[0].body)
            self.assertTrue(gata.requests[0].headers["Content-Type"].startswith("application/yaml"))


if __name__ == "__main__":
    unittest.main()

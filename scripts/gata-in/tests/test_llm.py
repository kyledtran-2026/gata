import json
import tempfile
import unittest
from pathlib import Path

from gata_in.commands.llm import classify, required_fields
from tests.fake_gata import FakeGata
from tests.test_main import run as cli

RUN = "01a28250-7a95-7b6d-b1af-d3f46c112f36"
REQUEST = json.dumps({
    "model": "m", "messages": [{"role": "user", "content": "Fragen zum Ventil – é"}],
    "response_format": {"type": "json_schema",
                        "json_schema": {"schema": {"type": "object", "required": ["questions"]}}},
}, ensure_ascii=False).encode("utf-8")


def answer(content, finish="stop", tokens=12):
    return json.dumps({"choices": [{"finish_reason": finish, "message": {"content": content}}],
                       "usage": {"completion_tokens": tokens}}).encode()


class ClassifyTest(unittest.TestCase):

    def test_results(self):
        req = ["questions"]
        self.assertEqual(("OK", "stop", 12), classify(200, answer('{"questions": []}'), req))
        self.assertEqual("OK", classify(200, answer('```json\n{"questions": []}\n```'), req)[0])
        self.assertEqual("TRUNCATED", classify(200, answer('{"quest', finish="length"), req)[0])
        self.assertEqual("EMPTY", classify(200, answer("  "), req)[0])
        self.assertEqual("INVALID_JSON", classify(200, answer("Sure! Here are"), req)[0])
        self.assertEqual("MISSING_FIELDS", classify(200, answer('{"q": []}'), req)[0])
        self.assertEqual("MISSING_FIELDS", classify(200, answer('["a"]'), req)[0])
        self.assertEqual("HTTP 503", classify(503, b"busy", req)[0])

    def test_required_fields(self):
        self.assertEqual(["questions"], required_fields(REQUEST))
        self.assertEqual([], required_fields(b'{"model": "m"}'))
        self.assertEqual([], required_fields(b"not json"))


class ReplayCommandTest(unittest.TestCase):

    def test_request_is_forwarded_byte_for_byte_without_the_gata_key(self):
        with FakeGata() as gata, FakeGata() as target, tempfile.TemporaryDirectory() as d:
            gata.route("GET", f"/api/v1/runs/{RUN}/llm-failures?kind=TRUNCATED",
                       [{"id": "f1", "runId": RUN, "step": 600, "kind": "TRUNCATED", "itemLabel": "chunk 12"},
                        {"id": "f2", "runId": RUN, "step": 600, "kind": "TRUNCATED", "itemLabel": "chunk 13"}])
            for f in ("f1", "f2"):
                gata.route("GET", f"/api/v1/runs/{RUN}/llm-failures/{f}/request?inlineImages=true&model=qwen3-14b",
                           (200, REQUEST))
            target.route("POST", "/v1/chat/completions", (200, answer('{"questions": ["a"]}')),
                         (200, answer('{"quest', finish="length")))
            code, out, _ = cli(["llm", "replay", "--run", RUN, "--kind", "truncated", "--model", "qwen3-14b",
                                "--server", f"{target.url}/v1/", "--target-api-key", "tk", "--save-to", d,
                                "--base-url", gata.url, "--api-key", "gata-key"])
            saved = sorted(p.name for p in Path(d).iterdir())

        self.assertEqual(0, code, out)
        sent = target.requests[0]
        self.assertEqual(REQUEST, sent.body)
        self.assertNotIn("X-API-Key", sent.headers)
        self.assertEqual("Bearer tk", sent.headers["Authorization"])
        self.assertIn("1 of 2 succeeded", out)
        self.assertEqual(["f1.request.json", "f1.response.json", "f2.request.json", "f2.response.json"], saved)

    def test_run_or_project_required(self):
        code, _, err = cli(["llm", "replay", "--server", "http://x/v1", "--api-key", "k"])
        self.assertEqual(2, code)
        self.assertIn("either --run or --project", err)

    def test_unreachable_target_is_a_result_not_a_crash(self):
        with FakeGata() as gata:
            gata.route("GET", f"/api/v1/runs/{RUN}/llm-failures",
                       [{"id": "f1", "runId": RUN, "step": 600, "kind": "TIMED_OUT", "itemLabel": "c"}])
            gata.route("GET", f"/api/v1/runs/{RUN}/llm-failures/f1/request?inlineImages=true", (200, REQUEST))
            code, out, _ = cli(["llm", "replay", "--run", RUN, "--server", "http://127.0.0.1:9/v1",
                                "--base-url", gata.url, "--api-key", "k"])
        self.assertEqual(0, code, out)
        self.assertIn("ERROR ConnectionRefusedError", out)
        self.assertIn("0 of 1 succeeded", out)


if __name__ == "__main__":
    unittest.main()

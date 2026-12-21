"""questions sample and questions export against the fake server; preview is in test_reports."""

import json
import os
import tempfile
import unittest
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from gata_in.client import GataClient
from gata_in.commands.questions import (SEED_BOUND, count_set_questions, export_file_name, numbered,
                                        sample_file_name, set_document_name)
from gata_in.registry import find
from tests.fake_gata import FakeGata
from tests.test_main import run as cli
from tests.test_menu import menu, quietly

PROJECT = "0195f0c2-0000-7000-8000-000000000001"
DOC = "0196a1b2-0000-7000-8000-000000000002"
DOC_2 = "0196a1b2-0000-7000-8000-000000000003"
RUN = "0196a1b2-0000-7000-8000-0000000000aa"
YAML = {"Content-Type": "application/yaml;charset=UTF-8"}


def evaluation_set(*ids, comment="GATA question sample"):
    """An evaluation set as GATA-IN writes it (Jackson YAML: sequences not indented)."""
    lines = [f"# {comment}", "# excludeOwnQuestion: each question ...", "---", "projects:", f'- "{PROJECT}"',
             "excludeOwnQuestion: true", "questions:"]
    for i in ids:
        lines += [f'- id: "{i}"', '  group: "TEXT"', '  question: "What torque - id: is applied?"', "  expect:",
                  '    pages:', '    - "6-11"', '    documents:', '    - "Peterbilt-579-Service.pdf"']
    return "\n".join(lines) + "\n"


def summary(questions=3, models=None):
    return {"documentId": DOC, "runId": RUN, "activeRun": True, "chunks": 4, "chunksWithQuestions": 2,
            "questions": questions, "failedSets": 1,
            "byKind": {"TEXT": {"chunks": 3, "chunksWithQuestions": 2, "questions": questions, "failedSets": 1},
                       "TABLE_ROWS": {"chunks": 1, "chunksWithQuestions": 0, "questions": 0, "failedSets": 0}},
            "byQuestionNo": {"1": 2, "2": 1},
            "models": models if models is not None else [{"model": "gemma-4", "promptVersion": "q7", "sets": 2}]}


def stored(chunk, no):
    return {"chunkId": chunk, "documentId": DOC, "fileName": "Peterbilt-579-Service.pdf", "ordinal": 1,
            "kind": "TEXT", "sectionPath": "CHAPTER 6", "pageLabels": ["6-11"], "questionNo": no,
            "question": f"Question {no}?", "model": "gemma-4", "promptVersion": "q7"}


class SampleTest(unittest.TestCase):

    def test_an_evaluation_sample_is_written_as_the_server_sent_it(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            body = evaluation_set("c1:1", "c2:3")
            route = (f"/api/v1/projects/{PROJECT}/questions/sample?n=10&seed=42&kinds=TEXT%2CFIGURE"
                     f"&maxQuestionNo=3&distinctChunks=false&documentIds={DOC}&documentIds={DOC_2}&format=evaluation")
            gata.route("GET", route, (200, body, YAML))
            out = Path(d, "set.yaml")
            code, text, err = cli(["questions", "sample", "--project", PROJECT, "--n", "10", "--seed", "42",
                                   "--kinds", "text, figure", "--max-question-no", "3", "--all-per-chunk",
                                   "--document", DOC, DOC_2, "--out", str(out), "--base-url", gata.url,
                                   "--api-key", "k"])
            self.assertEqual(0, code, err)
            self.assertEqual(body, out.read_text(encoding="utf-8"), "the set is kept byte for byte")
            self.assertEqual("application/yaml", gata.requests[0].headers["Accept"])
        self.assertIn(f"Wrote {out}: 2 of 10 questions from {PROJECT}, seed 42", text)
        self.assertNotIn("--seed", text, "the seed was given, so there is nothing to remind")
        self.assertIn("gata-in search evaluate --set", text)
        self.assertIn("fewer than 10", err)

    def test_without_a_seed_the_cli_picks_one_and_says_how_to_repeat_it(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            seen = []

            def answer(rec):
                seen.append(rec.path)
                return 200, evaluation_set("c1:1"), YAML

            gata._reply = answer  # every path: the seed in it is random
            code, text, err = cli(["questions", "sample", "--project", PROJECT, "--out", str(Path(d, "s.yaml")),
                                   "--base-url", gata.url, "--api-key", "k"])
        self.assertEqual(0, code, err)
        query = parse_qs(urlsplit(seen[0]).query)
        seed = int(query["seed"][0])
        self.assertTrue(0 <= seed < SEED_BOUND)
        self.assertEqual(["50"], query["n"], "the default n")
        self.assertNotIn("distinctChunks", query, "one per chunk is the server's default")
        self.assertIn(f"The same sample again: --seed {seed}", text)

    def test_a_json_sample_and_a_project_by_name(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", "/api/v1/customers?name=Peterbilt+Trucks", [{"id": "c1", "name": "Peterbilt Trucks"}])
            gata.route("GET", "/api/v1/customers/c1/projects?name=Service+Manuals",
                       [{"id": PROJECT, "name": "Service Manuals"}])
            result = {"projectId": PROJECT, "seed": 7, "n": 5, "returned": 1, "questions": [stored("c1", 1)]}
            gata.route("GET", f"/api/v1/projects/{PROJECT}/questions/sample?n=5&seed=7", result)
            out = Path(d, "s.json")
            code, text, err = cli(["questions", "sample", "--project", "Peterbilt Trucks/Service Manuals",
                                   "--n", "5", "--seed", "7", "--format", "json", "--out", str(out),
                                   "--base-url", gata.url, "--api-key", "k"])
            self.assertEqual(0, code, err)
            self.assertEqual(result, json.loads(out.read_text(encoding="utf-8")))
        self.assertIn("1 of 5 questions from Peterbilt Trucks/Service Manuals, seed 7", text)
        self.assertNotIn("search evaluate", text, "JSON is not an evaluation set")

    def test_values_the_server_would_refuse_are_usage_errors(self):
        for argv, message in ((["--kinds", "TABLE"], "unknown kind TABLE"),
                              (["--n", "1001"], "1001 is not between 1 and 1000"),
                              (["--max-question-no", "21"], "21 is not between 1 and 20"),
                              (["--document", "not-a-uuid"], "is not a UUID"),
                              (["--format", "xml"], "invalid choice")):
            code, _, err = cli(["questions", "sample", "--project", PROJECT, *argv,
                                "--base-url", "http://127.0.0.1:9", "--api-key", "k"])
            self.assertEqual(2, code, argv)
            self.assertIn(message, err)

    def test_file_names_say_how_to_draw_the_sample_again(self):
        self.assertEqual("sample-service-manuals-s42.yaml",
                         sample_file_name("Peterbilt Trucks/Service Manuals", 42, True))
        self.assertEqual(f"sample-{PROJECT}-s-3.json", sample_file_name(PROJECT, -3, False))


class ExportTest(unittest.TestCase):

    @staticmethod
    def page(gata, after, body, next_cursor=None, limit=1000):
        """Routes one evaluation page of the pinned run, with its next cursor in the header."""
        query = f"runId={RUN}" + (f"&after={after}" if after else "") + f"&limit={limit}&format=evaluation"
        headers = dict(YAML, **({"Gata-Next-Cursor": next_cursor} if next_cursor else {}))
        gata.route("GET", f"/api/v1/documents/{DOC}/questions?{query}", (200, body, headers))

    def test_pages_become_one_evaluation_file_each(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary", summary(3))
            self.page(gata, None, evaluation_set("c1:1", "c1:2"), next_cursor="djE6c1")
            self.page(gata, "djE6c1", evaluation_set("c2:1"))
            out = Path(d, "sets", "manual.yaml")
            code, text, err = cli(["questions", "export", "--document", DOC, "--out", str(out),
                                   "--base-url", gata.url, "--api-key", "k"])
            self.assertEqual(0, code, err)
            self.assertEqual(["manual-1.yaml", "manual-2.yaml"], sorted(p.name for p in out.parent.iterdir()))
            self.assertEqual(evaluation_set("c2:1"), Path(d, "sets", "manual-2.yaml").read_text(encoding="utf-8"))
            paths = [r.path for r in gata.requests]
        self.assertEqual(3, len(paths), "the summary, then two pages")
        self.assertIn(f"runId={RUN}", paths[2], "the summary's run is pinned on every page")
        self.assertIn("3 questions on 2 of 4 chunks; 1 chunk(s) with a failed question set", text)
        self.assertIn("Model gemma-4, prompt q7", text)
        self.assertIn("manual-1.yaml: 2 questions", text)

    def test_one_page_is_one_file_without_a_number(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary?runId={RUN}", summary(1))
            self.page(gata, None, evaluation_set("c1:1"), limit=200)
            out = Path(d, "q.yaml")
            code, _, err = cli(["questions", "export", "--document", DOC, "--run", RUN, "--limit", "200",
                                "--out", str(out), "--base-url", gata.url, "--api-key", "k"])
            self.assertEqual(0, code, err)
            self.assertTrue(out.is_file())

    def test_json_pages_are_joined_and_named_after_the_document(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary", summary(3))
            base = f"/api/v1/documents/{DOC}/questions?runId={RUN}"
            gata.route("GET", f"{base}&limit=2", {"questions": [stored("c1", 1), stored("c1", 2)], "next": "n1"})
            gata.route("GET", f"{base}&after=n1&limit=2", {"questions": [stored("c2", 1)], "next": None})
            code, text, err = cli(["questions", "export", "--document", DOC, "--format", "json", "--limit", "2",
                                   "--out", str(Path(d, "x.json")), "--base-url", gata.url, "--api-key", "k"])
            self.assertEqual(0, code, err)
            written = json.loads(Path(d, "x.json").read_text(encoding="utf-8"))
        self.assertEqual(RUN, written["runId"])
        self.assertEqual(["c1", "c1", "c2"], [q["chunkId"] for q in written["questions"]])
        self.assertEqual("questions-peterbilt-579-service.json", export_file_name("Peterbilt-579-Service.pdf", False))

    def test_a_count_that_changed_during_the_export_fails(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary", summary(3))
            self.page(gata, None, evaluation_set("c1:1", "c1:2"))
            code, _, err = cli(["questions", "export", "--document", DOC, "--out", str(Path(d, "q.yaml")),
                                "--base-url", gata.url, "--api-key", "k"])
        self.assertEqual(1, code)
        self.assertIn("counted 3 questions but the pages held 2", err)

    def test_a_run_without_questions_writes_nothing(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary", summary(0, models=[]))
            code, text, _ = cli(["questions", "export", "--document", DOC, "--out", str(Path(d, "q.yaml")),
                                 "--base-url", gata.url, "--api-key", "k"])
            self.assertEqual(0, code)
            self.assertEqual([], list(Path(d).iterdir()))
            self.assertEqual(1, len(gata.requests), "no page is asked for")
        self.assertIn("Nothing to export", text)

    def test_two_models_are_listed(self):
        with FakeGata() as gata:
            two = [{"model": "gemma-4", "promptVersion": "q7", "sets": 2},
                   {"model": "gemma-4", "promptVersion": "q8", "sets": 1}]
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary", summary(0, models=two))
            _, text, _ = cli(["questions", "export", "--document", DOC, "--base-url", gata.url, "--api-key", "k"])
        self.assertIn("Written by more than one model or prompt version", text)
        self.assertIn("q8", text)

    def test_an_evaluation_page_is_at_most_what_the_evaluator_takes(self):
        code, _, err = cli(["questions", "export", "--document", DOC, "--limit", "1001",
                            "--base-url", "http://127.0.0.1:9", "--api-key", "k"])
        self.assertEqual(2, code)
        self.assertIn("--limit is at most 1000 with --format evaluation", err)

    def test_server_refusals_exit_1_with_the_problem(self):
        with FakeGata() as gata:
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary",
                       (404, {"status": 404, "title": "Not Found", "detail": f"Document {DOC} has no completed run yet"}))
            code, _, err = cli(["questions", "export", "--document", DOC, "--base-url", gata.url, "--api-key", "k"])
        self.assertEqual(1, code)
        self.assertIn("has no completed run yet", err)


class HelpersTest(unittest.TestCase):

    def test_the_default_evaluation_file_is_named_after_the_document(self):
        self.assertEqual("Peterbilt-579-Service.pdf", set_document_name(evaluation_set("a:1")))
        self.assertEqual('Parts "B" list.pdf', set_document_name('  documents:\n  - "Parts \\"B\\" list.pdf"\n'))
        self.assertIsNone(set_document_name(evaluation_set()))

    def test_the_default_name_without_out(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", f"/api/v1/documents/{DOC}/questions/summary", summary(1))
            ExportTest.page(gata, None, evaluation_set("c1:1"))
            cwd = os.getcwd()
            os.chdir(d)
            try:
                code, _, err = cli(["questions", "export", "--document", DOC, "--base-url", gata.url, "--api-key", "k"])
            finally:
                os.chdir(cwd)
            self.assertEqual(0, code, err)
            self.assertEqual(["questions-peterbilt-579-service.yaml"], [p.name for p in Path(d).iterdir()])

    def test_numbered_files(self):
        self.assertEqual([Path("q.yaml")], numbered(Path("q.yaml"), 1))
        self.assertEqual([Path("d/q-1.yaml"), Path("d/q-2.yaml")], numbered(Path("d/q.yaml"), 2))

    def test_questions_are_counted_by_their_ids_not_by_text_that_looks_like_one(self):
        self.assertEqual(2, count_set_questions(evaluation_set("a:1", "b:1")))
        self.assertEqual(0, count_set_questions(evaluation_set()))
        self.assertEqual(1, count_set_questions("questions:\n  - id: x\n    question: y\n"), "indented sequences too")

    def test_response_headers_are_read_in_any_case(self):
        with FakeGata() as gata:
            gata.route("GET", "/x", (200, "a: 1\n", {**YAML, "Gata-Next-Cursor": "abc"}))
            response = GataClient(gata.url, "k").get_as("/x", "application/yaml")
        self.assertEqual("abc", response.header("gata-next-cursor"))
        self.assertEqual("abc", response.header("Gata-Next-Cursor"))
        self.assertTrue(response.header("Content-Type").startswith("application/yaml"))


class MenuTest(unittest.TestCase):

    def test_export_from_the_menu_with_a_typed_choice_in_any_case(self):
        m, _ = menu("http://127.0.0.1:9", DOC, "", "JSON", "", "")
        argv, _ = quietly(m.collect, find("questions", "export"))
        self.assertEqual(["--document", DOC, "--format", "json"], argv)


if __name__ == "__main__":
    unittest.main()

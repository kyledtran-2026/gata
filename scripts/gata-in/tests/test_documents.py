import os
import tempfile
import unittest
from argparse import Namespace
from pathlib import Path

from gata_in.commands.documents import build_request, collect_files
from gata_in.registry import UsageError
from tests.fake_gata import FakeGata
from tests.test_main import run as cli


def ns(**kw):
    base = dict(set=None, customer=None, customer_descr=None, project=None, project_descr=None, files=None,
                list=None, recursive=False, increment_run=False, dry_run=False)
    return Namespace(**{**base, **kw})


class CollectFilesTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = Path(self.tmp.name)
        for name in ("a.pdf", "b.docx", "notes.log", "sub/c.pdf"):
            (self.d / name).parent.mkdir(parents=True, exist_ok=True)
            (self.d / name).write_bytes(b"x")

    def tearDown(self):
        self.tmp.cleanup()

    def names(self, files):
        return [f.relative_to(self.d.resolve()).as_posix() for f in files]

    def test_directory_takes_supported_files_only(self):
        self.assertEqual(["a.pdf", "b.docx"], self.names(collect_files([str(self.d)], None, False)))

    def test_recursive_directory(self):
        self.assertEqual(["a.pdf", "b.docx", "sub/c.pdf"], self.names(collect_files([str(self.d)], None, True)))

    def test_glob_and_duplicates_and_explicit_unsupported_file(self):
        files = collect_files([str(self.d / "*.pdf"), str(self.d / "a.pdf"), str(self.d / "notes.log")], None, False)
        self.assertEqual(["a.pdf", "notes.log"], self.names(files))

    def test_list_file_with_comments_quotes_and_bom(self):
        lst = self.d / "list.txt"
        lst.write_text(f'\ufeff# manuals\n"{self.d / "b.docx"}"\n\n{self.d / "a.pdf"}\n', encoding="utf-8")
        self.assertEqual(["b.docx", "a.pdf"], self.names(collect_files([], str(lst), False)))


class BuildRequestTest(unittest.TestCase):
    SETS = {"peterbilt": {"customer": "Peterbilt Trucks", "project": "Service Manuals", "files": "D:/m/*.pdf", "recursive": True}}

    def test_set_values_with_command_line_overrides(self):
        r = build_request(ns(set="peterbilt", project="Other", files=["x.pdf"]), self.SETS)
        self.assertEqual(("Peterbilt Trucks", "Other", ["x.pdf"], True), (r.customer, r.project, r.files, r.recursive))

    def test_set_files_as_a_single_string(self):
        self.assertEqual(["D:/m/*.pdf"], build_request(ns(set="peterbilt"), self.SETS).files)

    def test_unknown_set_and_unknown_key(self):
        with self.assertRaises(UsageError):
            build_request(ns(set="nope"), self.SETS)
        with self.assertRaises(UsageError) as e:
            build_request(ns(set="x"), {"x": {"customer": "C", "project": "P", "prj": "typo"}})
        self.assertIn("prj", str(e.exception))

    def test_customer_and_project_required(self):
        with self.assertRaises(UsageError):
            build_request(ns(customer="C"), {})


class UploadCommandTest(unittest.TestCase):

    def setUp(self):
        self.gata = FakeGata().__enter__()
        self.base = ["--base-url", self.gata.url, "--api-key", "k"]
        self.tmp = tempfile.TemporaryDirectory()
        self.file = Path(self.tmp.name, "manual.pdf")
        self.file.write_bytes(b"%PDF")
        self.gata.route("GET", "/api/v1/customers?name=Peterbilt+Trucks",
                        [{"id": "c1", "name": "Peterbilt Trucks", "objectName": "peterbilt-trucks", "description": None}])
        self.gata.route("GET", "/api/v1/customers/c1/projects?name=Service+Manuals", [])

    def tearDown(self):
        self.gata.__exit__(None, None, None)
        self.tmp.cleanup()

    def test_creates_the_project_and_uploads(self):
        self.gata.route("POST", "/api/v1/customers/c1/projects",
                        (201, {"id": "p1", "name": "Service Manuals", "objectName": "service-manuals"}))
        self.gata.route("POST", "/api/v1/projects/p1/documents",
                        (201, {"action": "CREATED", "documentId": "d1", "versionNo": 1, "runNo": 1, "runId": "r1"}))
        code, out, _ = cli(["documents", "upload", "--customer", "Peterbilt Trucks", "--project", "Service Manuals",
                            "--files", str(self.file), *self.base])
        self.assertEqual(0, code, out)
        self.assertIn("Customer: using existing 'Peterbilt Trucks'", out)
        self.assertIn("Project:  created 'Service Manuals'", out)
        self.assertIn("[1/1] manual.pdf: CREATED", out)
        self.assertIn("Done: 1 succeeded, 0 failed", out)

    def test_dry_run_changes_nothing(self):
        code, out, _ = cli(["documents", "upload", "--customer", "Peterbilt Trucks", "--project", "Service Manuals",
                            "--files", str(self.file), "--dry-run", *self.base])
        self.assertEqual(0, code, out)
        self.assertIn("would create 'Service Manuals'", out)
        self.assertIn("Would upload 1 file(s)", out)
        self.assertEqual(["GET", "GET"], [r.method for r in self.gata.requests])

    def test_missing_files_stop_before_any_request(self):
        code, _, err = cli(["documents", "upload", "--customer", "Peterbilt Trucks", "--project", "Service Manuals",
                            "--files", os.path.join(self.tmp.name, "nope.pdf"), *self.base])
        self.assertEqual(2, code)
        self.assertIn("no files to upload", err)
        self.assertEqual([], self.gata.requests)


if __name__ == "__main__":
    unittest.main()

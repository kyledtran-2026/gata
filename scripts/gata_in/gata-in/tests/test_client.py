import tempfile
import unittest
from pathlib import Path

from gata_in.client import ApiError, GataClient, UnreachableError, path
from tests.fake_gata import FakeGata


class PathTest(unittest.TestCase):

    def test_segments_are_encoded_and_none_dropped(self):
        self.assertEqual("/api/v1/customers?name=Peterbilt+Trucks",
                         path("/api/v1/customers", query={"name": "Peterbilt Trucks", "x": None}))
        self.assertEqual("/api/v1/runs/a%2Fb/retrigger", path("/api/v1/runs/{}/retrigger", "a/b"))

    def test_lists_repeat_and_booleans_are_lowercase(self):
        self.assertEqual("/r?state=FAILED&state=HELD&onlyGaps=true",
                         path("/r", query={"state": ["FAILED", "HELD"], "onlyGaps": True}))


class ClientTest(unittest.TestCase):

    def setUp(self):
        self.gata = FakeGata().__enter__()
        self.client = GataClient(self.gata.url, "secret")

    def tearDown(self):
        self.gata.__exit__(None, None, None)

    def test_sends_the_key_and_reads_json(self):
        self.gata.route("GET", "/api/v1/customers", [{"id": "c1"}])
        self.assertEqual([{"id": "c1"}], self.client.get("/api/v1/customers"))
        self.assertEqual("secret", self.gata.requests[0].headers["X-API-Key"])

    def test_post_json_body(self):
        self.gata.route("POST", "/api/v1/customers", (201, {"id": "c2"}))
        self.assertEqual({"id": "c2"}, self.client.post("/api/v1/customers", {"name": "N"}))
        self.assertEqual(b'{"name": "N"}', self.gata.requests[0].body)

    def test_problem_detail_message(self):
        self.gata.route("POST", "/api/v1/runs/r1/retrigger",
                        (409, {"status": 409, "title": "Conflict", "detail": "run r1 is not FAILED"}))
        with self.assertRaises(ApiError) as e:
            self.client.post("/api/v1/runs/r1/retrigger")
        self.assertEqual(409, e.exception.status)
        self.assertEqual("POST /api/v1/runs/r1/retrigger: 409 Conflict: run r1 is not FAILED", str(e.exception))

    def test_non_json_error_shows_the_body(self):
        self.gata.route("GET", "/x", (502, "<html><body>Bad   gateway</body></html>"))
        with self.assertRaises(ApiError) as e:
            self.client.get("/x")
        self.assertEqual("GET /x: 502 Bad Gateway: <html><body>Bad gateway</body></html>", str(e.exception))

    def test_ok_statuses_are_returned(self):
        self.gata.route("POST", "/y", (409, {"action": "IN_PROGRESS"}))
        self.assertEqual({"action": "IN_PROGRESS"}, self.client.post("/y", ok=(200, 409)))

    def test_raw_body_is_untouched(self):
        raw = '{"model":"m","messages":[{"content":"é \\u00e9"}]}'.encode()
        self.gata.route("GET", "/raw", (200, raw))
        self.assertEqual(raw, self.client.get_raw("/raw"))

    def test_streamed_upload(self):
        self.gata.route("POST", "/api/v1/projects/p1/documents?incrementRun=true", (201, {"action": "CREATED"}))
        with tempfile.TemporaryDirectory() as d:
            f = Path(d, "manual.pdf")
            f.write_bytes(b"%PDF-1.7 body")
            r = self.client.upload("p1", f, increment_run=True)
        self.assertEqual({"action": "CREATED"}, r.json())
        rec = self.gata.requests[0]
        self.assertIn(b'filename="manual.pdf"', rec.body)
        self.assertIn(b"%PDF-1.7 body", rec.body)
        self.assertEqual(str(len(rec.body)), rec.headers["Content-Length"])


class UnreachableTest(unittest.TestCase):

    def test_refused_connection(self):
        gata = FakeGata()
        url = gata.url
        gata.server.server_close()  # the port is free again, nothing listens
        with self.assertRaises(UnreachableError) as e:
            GataClient(url, "k").get("/api/v1/customers")
        self.assertIn("cannot reach", str(e.exception))


if __name__ == "__main__":
    unittest.main()

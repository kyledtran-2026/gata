"""
A stand-in for GATA-IN on a local port: routes answer with canned responses and every request is
recorded, so client and command tests run without a server, a database or a network.

    with FakeGata() as gata:
        gata.route("GET", "/api/v1/runs/r1", {"currentStep": 1000})
        client = GataClient(gata.url, "k")
"""

from __future__ import annotations

import json
import threading
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Callable


@dataclass
class Recorded:
    method: str
    path: str
    headers: dict[str, str]
    body: bytes


# (status, payload) or (status, payload, headers); headers may set Content-Type for a str payload.
Reply = tuple | Callable[["Recorded"], tuple]


class FakeGata:
    def __init__(self) -> None:
        self.routes: dict[tuple[str, str], list[Reply]] = {}
        self.requests: list[Recorded] = []
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def _handle(self) -> None:
                length = int(self.headers.get("Content-Length") or 0)
                body = self.rfile.read(length) if length else b""
                rec = Recorded(self.command, self.path, dict(self.headers), body)
                fake.requests.append(rec)
                status, payload, *rest = fake._reply(rec)
                extra = dict(rest[0]) if rest else {}
                if isinstance(payload, (bytes, str)):
                    data = payload.encode() if isinstance(payload, str) else payload
                    ctype = extra.pop("Content-Type", "text/plain")
                else:
                    data = json.dumps(payload).encode()
                    ctype = "application/problem+json" if status >= 400 else "application/json"
                self.send_response(status)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(data)))
                for name, value in extra.items():
                    self.send_header(name, value)
                self.end_headers()
                self.wfile.write(data)

            do_GET = do_POST = do_PUT = do_DELETE = _handle

            def log_message(self, *args: Any) -> None:  # keep test output clean
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"

    def route(self, method: str, path: str, *replies: Any, status: int = 200) -> None:
        """
        Each reply is a payload (answered with `status`), a (status, payload) or (status, payload,
        headers) tuple, or a function of the request. Several replies are answered in turn and the last one repeats, which is how
        a polled run moves from RUNNING to DONE.
        """
        self.routes[(method, path)] = [r if callable(r) or isinstance(r, tuple) else (status, r)
                                       for r in replies]

    def _reply(self, rec: Recorded) -> tuple[int, Any]:
        replies = self.routes.get((rec.method, rec.path))
        if not replies:
            return 404, {"status": 404, "title": "Not Found", "detail": f"no route {rec.method} {rec.path}"}
        reply = replies.pop(0) if len(replies) > 1 else replies[0]
        return reply(rec) if callable(reply) else reply

    def __enter__(self) -> "FakeGata":
        # A short poll interval: shutdown() waits for the next poll, 0.5 s by default per test.
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True).start()
        return self

    def __exit__(self, *exc: Any) -> None:
        self.server.shutdown()
        self.server.server_close()

"""
HTTP client for GATA-IN, on http.client so the CLI needs nothing beyond the standard library.

One connection per request: commands make a handful of calls, or one every few seconds when
polling, so a pool would add state without saving anything noticeable.
"""

from __future__ import annotations

import http.client
import json
import mimetypes
import socket
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Iterable, Iterator, Mapping
from urllib.parse import quote, urlencode, urlsplit

DEFAULT_TIMEOUT = 300  # seconds per socket read or write, not for the whole request
CHUNK_SIZE = 1024 * 1024
MAX_RAW_ERROR = 500  # characters of a non-JSON error body to show


class GataError(Exception):
    """A call to GATA-IN that did not succeed. The message is ready to print."""


class ApiError(GataError):
    """
    A non-success HTTP status. GATA-IN answers errors as ProblemDetail JSON; the message is
    "<status> <title>: <detail>", or the start of the raw body when the body is not JSON
    (a proxy's HTML page, for example).
    """

    def __init__(self, method: str, path: str, status: int, body: str):
        self.method = method
        self.path = path
        self.status = status
        self.body = body
        self.problem: dict[str, Any] | None = None
        try:
            parsed = json.loads(body) if body else None
            if isinstance(parsed, dict):
                self.problem = parsed
        except ValueError:
            pass
        super().__init__(f"{method} {path}: {self.describe()}")

    def describe(self) -> str:
        if self.problem:
            title = self.problem.get("title") or http.client.responses.get(self.status, "")
            detail = self.problem.get("detail")
            return f"{self.status} {title}: {detail}" if detail else f"{self.status} {title}"
        text = " ".join(self.body.split())
        if len(text) > MAX_RAW_ERROR:
            text = text[:MAX_RAW_ERROR] + "…"
        reason = http.client.responses.get(self.status, "")
        return f"{self.status} {reason}: {text}" if text else f"{self.status} {reason}"


class UnreachableError(GataError):
    """No HTTP response at all: refused, timed out, unknown host."""


@dataclass(frozen=True)
class Response:
    status: int
    body: bytes
    # Lower-cased names: HTTP header names are case-insensitive, and http.client keeps them as sent.
    headers: Mapping[str, str] = field(default_factory=dict)

    def header(self, name: str) -> str | None:
        return self.headers.get(name.lower())

    @property
    def text(self) -> str:
        return self.body.decode("utf-8", errors="replace")

    def json(self) -> Any:
        return json.loads(self.body) if self.body else None


def path(template: str, *segments: Any, query: Mapping[str, Any] | None = None) -> str:
    """
    Builds a request path with each segment URL-encoded and the query from a mapping. A list
    value repeats the parameter (state=FAILED&state=HELD) and None values are left out, so
    optional filters can be passed straight through.
    """
    built = template.format(*(quote(str(s), safe="") for s in segments))
    if query:
        pairs = [(k, v) for k, v in query.items() if v is not None]
        pairs = [(k, str(v).lower() if isinstance(v, bool) else v) for k, v in pairs]
        if pairs:
            built += "?" + urlencode(pairs, doseq=True)
    return built


def post_elsewhere(url: str, body: bytes, headers: Mapping[str, str], timeout: float) -> tuple[int, bytes]:
    """
    POST to a server that is not GATA-IN (a model server for llm replay): no X-API-Key, so the
    GATA key never leaves for a third party, and any status is returned rather than raised.
    socket.timeout and OSError propagate for the caller to classify.
    """
    parts = urlsplit(url)
    if parts.scheme not in ("http", "https") or not parts.hostname:
        raise ValueError(f"Invalid URL: {url}")
    cls = http.client.HTTPSConnection if parts.scheme == "https" else http.client.HTTPConnection
    conn = cls(parts.hostname, parts.port, timeout=timeout)
    try:
        target = parts.path + (f"?{parts.query}" if parts.query else "")
        conn.request("POST", target, body=body, headers={"Content-Length": str(len(body)), **headers})
        resp = conn.getresponse()
        return resp.status, resp.read()
    finally:
        conn.close()


class GataClient:
    """JSON in and out, API key on every request, errors raised as GataError."""

    def __init__(self, base_url: str, api_key: str):
        parts = urlsplit(base_url.rstrip("/"))
        if parts.scheme not in ("http", "https") or not parts.hostname:
            raise ValueError(f"Invalid URL: {base_url}")
        self.base_url = base_url.rstrip("/")
        self.scheme = parts.scheme
        self.host = parts.hostname
        self.port = parts.port
        self.prefix = parts.path  # empty unless GATA runs under a context path
        self.api_key = api_key

    # ------------------------------------------------------------------ core

    def request(self, method: str, request_path: str, body: bytes | Iterable[bytes] | None = None,
                headers: Mapping[str, str] | None = None, ok: Iterable[int] = (200, 201, 202, 204),
                timeout: float = DEFAULT_TIMEOUT) -> Response:
        all_headers = {"X-API-Key": self.api_key, "Accept": "application/json", **(headers or {})}
        cls = http.client.HTTPSConnection if self.scheme == "https" else http.client.HTTPConnection
        conn = cls(self.host, self.port, timeout=timeout)
        try:
            conn.request(method, self.prefix + request_path, body=body, headers=all_headers)
            resp = conn.getresponse()
            data = resp.read()
            response_headers = {name.lower(): value for name, value in resp.getheaders()}
        except socket.timeout as e:
            raise UnreachableError(f"{method} {request_path}: no answer from {self.base_url} "
                                   f"within {timeout:g} s") from e
        except OSError as e:
            # ConnectionRefusedError, socket.gaierror, ssl errors: all OSError.
            raise UnreachableError(f"{method} {request_path}: cannot reach {self.base_url} ({e})") from e
        finally:
            conn.close()
        if resp.status not in set(ok):
            raise ApiError(method, request_path, resp.status, data.decode("utf-8", errors="replace"))
        return Response(resp.status, data, response_headers)

    def get(self, request_path: str, timeout: float = DEFAULT_TIMEOUT) -> Any:
        return self.request("GET", request_path, timeout=timeout).json()

    def post(self, request_path: str, payload: Any = None, timeout: float = DEFAULT_TIMEOUT,
             ok: Iterable[int] = (200, 201, 202, 204)) -> Any:
        if payload is None:
            return self.request("POST", request_path, timeout=timeout, ok=ok).json()
        data = json.dumps(payload).encode("utf-8")
        return self.request("POST", request_path, body=data, timeout=timeout, ok=ok,
                            headers={"Content-Type": "application/json"}).json()

    def post_bytes(self, request_path: str, body: bytes, content_type: str, timeout: float = DEFAULT_TIMEOUT) -> Any:
        """A non-JSON request body (YAML, for search evaluate), JSON answer."""
        return self.request("POST", request_path, body=body, timeout=timeout,
                            headers={"Content-Type": content_type}).json()

    def get_as(self, request_path: str, accept: str, timeout: float = DEFAULT_TIMEOUT) -> Response:
        """
        A non-JSON answer (an evaluation set in YAML), with its headers: a YAML body has no field
        for paging, so the next cursor comes in a header.
        """
        return self.request("GET", request_path, timeout=timeout, headers={"Accept": accept})

    def get_raw(self, request_path: str, timeout: float = DEFAULT_TIMEOUT) -> bytes:
        """The body as bytes, untouched: for requests that are forwarded as they are."""
        return self.request("GET", request_path, timeout=timeout).body

    # ------------------------------------------------------------------ uploads

    def upload(self, project_id: str, file: Path, increment_run: bool = False) -> Response:
        """
        Multipart upload streamed from disk. Content-Length is computed up front so the server
        gets a normal (not chunked) request, which every proxy and Tomcat handle the same way.
        409 is IN_PROGRESS: its body is still an UploadResult, so it is returned, not raised.
        """
        boundary = uuid.uuid4().hex
        filename = file.name.replace('"', "%22")
        content_type = mimetypes.guess_type(file.name)[0] or "application/octet-stream"
        head = (f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'
                f"Content-Type: {content_type}\r\n\r\n").encode("utf-8")
        tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
        length = len(head) + file.stat().st_size + len(tail)

        def body() -> Iterator[bytes]:
            yield head
            with file.open("rb") as f:
                while chunk := f.read(CHUNK_SIZE):
                    yield chunk
            yield tail

        return self.request(
            "POST", path("/api/v1/projects/{}/documents", project_id,
                         query={"incrementRun": True if increment_run else None}),
            body=body(), ok=(200, 201, 202, 409),
            headers={"Content-Type": f"multipart/form-data; boundary={boundary}",
                     "Content-Length": str(length)})

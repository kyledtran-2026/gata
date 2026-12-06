#!/usr/bin/env python3
"""
Find or create a GATA customer and project, then upload documents to the project.

Examples (Windows):
    py gata_upload.py --customer "US Navy" --customer-descr "United States Navy" ^
        --prj "AWE Manuals" --upload-files D:\\Peaxy\\AWE\\manuals\\*.pdf

    py gata_upload.py --customer "US Navy" --prj "AWE Manuals" --upload-list manuals.txt

    py gata_upload.py --customer "US Navy" --prj "AWE Manuals" --upload-files D:\\Peaxy\\AWE\\manuals --recursive

The server URL and API key come from --url / --api-key, or the GATA_URL / GATA_API_KEY
environment variables.

Only the standard library is used, so the script runs on a fresh Python 3.10+ install with
nothing to pip install. Uploads are streamed from disk, so a 500 MB file is not loaded into memory.
"""

from __future__ import annotations

import argparse
import glob
import http.client
import json
import mimetypes
import os
import sys
import uuid
from dataclasses import dataclass
from pathlib import Path
from typing import Iterator
from urllib.parse import quote, urlsplit

# Extensions in gata_doctypes. Used only when expanding a directory, so a folder of mixed
# files does not send .txt or .xlsx files the server would reject anyway. Files named
# explicitly are always sent and the server decides.
SUPPORTED_EXTENSIONS = {".pdf", ".doc", ".docx", ".png", ".jpg", ".jpeg"}

# Large uploads and a busy server can be slow; this is the socket timeout per read or write,
# not for the whole request.
TIMEOUT_SECONDS = 300
CHUNK_SIZE = 1024 * 1024


class ApiError(Exception):
    """A non-success HTTP response, with the problem detail from the server when it sent one."""

    def __init__(self, method: str, path: str, status: int, body: str):
        self.status = status
        detail = body
        try:
            problem = json.loads(body)
            detail = problem.get("detail") or problem.get("title") or body
        except (ValueError, AttributeError):
            pass
        super().__init__(f"{method} {path} -> HTTP {status}: {detail}")


@dataclass
class Response:
    status: int
    body: str

    def json(self):
        return json.loads(self.body) if self.body else None


class GataClient:
    """Thin client over http.client: one connection per request, JSON in and out."""

    def __init__(self, base_url: str, api_key: str):
        parts = urlsplit(base_url.rstrip("/"))
        if parts.scheme not in ("http", "https") or not parts.hostname:
            raise ValueError(f"Invalid URL: {base_url}")
        self.scheme = parts.scheme
        self.host = parts.hostname
        self.port = parts.port
        self.prefix = parts.path  # empty unless GATA runs under a context path
        self.api_key = api_key

    def _connection(self) -> http.client.HTTPConnection:
        cls = http.client.HTTPSConnection if self.scheme == "https" else http.client.HTTPConnection
        return cls(self.host, self.port, timeout=TIMEOUT_SECONDS)

    def request(self, method: str, path: str, body=None, headers: dict | None = None,
                ok: tuple[int, ...] = (200, 201)) -> Response:
        all_headers = {"X-API-Key": self.api_key, "Accept": "application/json", **(headers or {})}
        conn = self._connection()
        try:
            conn.request(method, self.prefix + path, body=body, headers=all_headers)
            resp = conn.getresponse()
            text = resp.read().decode("utf-8", errors="replace")
        finally:
            conn.close()
        if resp.status not in ok:
            raise ApiError(method, path, resp.status, text)
        return Response(resp.status, text)

    def get_json(self, path: str):
        return self.request("GET", path).json()

    def post_json(self, path: str, payload: dict):
        data = json.dumps(payload).encode("utf-8")
        return self.request("POST", path, body=data,
                            headers={"Content-Type": "application/json"}).json()

    def upload(self, project_id: str, file: Path, increment_run: bool) -> Response:
        """
        Multipart upload streamed from disk. Content-Length is computed up front so the server
        gets a normal (not chunked) request, which every proxy and Tomcat handle the same way.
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

        path = f"/api/v1/projects/{project_id}/documents"
        if increment_run:
            path += "?incrementRun=true"
        # 409 is IN_PROGRESS: the body is still an UploadResult, so it is read, not raised.
        return self.request("POST", path, body=body(), ok=(200, 201, 202, 409), headers={
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "Content-Length": str(length),
        })


# ---------------------------------------------------------------------------- find or create

def find_or_create_customer(client: GataClient, name: str, descr: str | None, dry_run: bool) -> dict | None:
    found = client.get_json(f"/api/v1/customers?name={quote(name)}")
    if found:
        customer = found[0]
        print(f"Customer: using existing '{customer['name']}' ({customer['id']}, {customer['objectName']})")
        warn_if_description_differs("customer", customer, descr)
        return customer
    if dry_run:
        print(f"Customer: would create '{name}'")
        return None
    try:
        customer = client.post_json("/api/v1/customers", without_none({"name": name, "description": descr}))
    except ApiError as e:
        # 409: someone created it between the lookup and the create. Use theirs.
        if e.status != 409:
            raise
        customer = client.get_json(f"/api/v1/customers?name={quote(name)}")[0]
        print(f"Customer: created concurrently, using '{customer['name']}' ({customer['id']})")
        return customer
    print(f"Customer: created '{customer['name']}' ({customer['id']}, {customer['objectName']})")
    return customer


def find_or_create_project(client: GataClient, customer_id: str | None, name: str, descr: str | None,
                           dry_run: bool) -> dict | None:
    if customer_id is None:  # dry run with a customer that does not exist yet
        print(f"Project:  would create '{name}'")
        return None
    base = f"/api/v1/customers/{customer_id}/projects"
    found = client.get_json(f"{base}?name={quote(name)}")
    if found:
        project = found[0]
        print(f"Project:  using existing '{project['name']}' ({project['id']}, {project['objectName']})")
        warn_if_description_differs("project", project, descr)
        return project
    if dry_run:
        print(f"Project:  would create '{name}'")
        return None
    try:
        project = client.post_json(base, without_none({"name": name, "description": descr}))
    except ApiError as e:
        if e.status != 409:
            raise
        project = client.get_json(f"{base}?name={quote(name)}")[0]
        print(f"Project:  created concurrently, using '{project['name']}' ({project['id']})")
        return project
    print(f"Project:  created '{project['name']}' ({project['id']}, {project['objectName']})")
    return project


def warn_if_description_differs(kind: str, record: dict, descr: str | None) -> None:
    # The script never changes an existing record; a different description is only reported.
    if descr is not None and (record.get("description") or "") != descr:
        print(f"  note: existing {kind} description is {record.get('description')!r}; not changed")


def without_none(d: dict) -> dict:
    return {k: v for k, v in d.items() if v is not None}


# ---------------------------------------------------------------------------- file selection

def collect_files(items: list[str], list_file: str | None, recursive: bool) -> list[Path]:
    """
    Turns the arguments into a list of files, in the order given, without duplicates.
    Each item may be a file, a directory, or a glob pattern. Patterns are expanded here because
    cmd.exe and PowerShell pass *.pdf through to the program unexpanded.
    """
    raw = list(items)
    if list_file:
        for line in Path(list_file).read_text(encoding="utf-8-sig").splitlines():
            line = line.strip().strip('"')
            if line and not line.startswith("#"):
                raw.append(line)

    files: list[Path] = []
    for item in raw:
        path = Path(item)
        if path.is_dir():
            pattern = "**/*" if recursive else "*"
            files.extend(sorted(p for p in path.glob(pattern)
                                if p.is_file() and p.suffix.lower() in SUPPORTED_EXTENSIONS))
        elif path.is_file():
            files.append(path)
        elif glob.has_magic(item):
            matches = sorted(Path(m) for m in glob.glob(item, recursive=recursive) if Path(m).is_file())
            if not matches:
                print(f"warning: no files match {item}", file=sys.stderr)
            files.extend(matches)
        else:
            print(f"warning: not found: {item}", file=sys.stderr)

    unique: dict[Path, None] = {}
    for f in files:
        unique.setdefault(f.resolve(), None)
    return list(unique)


# ---------------------------------------------------------------------------- main

def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    p = argparse.ArgumentParser(
        description="Find or create a GATA customer and project, then upload documents.",
        epilog="Files may be paths, directories, or glob patterns such as D:\\manuals\\*.pdf.")
    p.add_argument("--customer", required=True, help="customer name (matched case-insensitively)")
    p.add_argument("--customer-descr", help="description, used only when the customer is created")
    p.add_argument("--prj", "--project", dest="prj", required=True,
                   help="project name (matched case-insensitively within the customer)")
    p.add_argument("--prj-descr", "--project-descr", dest="prj_descr",
                   help="description, used only when the project is created")
    p.add_argument("--upload-files", nargs="+", default=[], metavar="PATH",
                   help="files, directories, or glob patterns to upload")
    p.add_argument("--upload-list", metavar="FILE",
                   help="text file with one path, directory, or pattern per line (# starts a comment)")
    p.add_argument("--recursive", action="store_true",
                   help="include subdirectories when a directory or ** pattern is given")
    p.add_argument("--increment-run", action="store_true",
                   help="start a new run even when the file is unchanged (incrementRun=true)")
    p.add_argument("--url", default=os.environ.get("GATA_URL", "http://localhost:8908"),
                   help="GATA base URL (default: GATA_URL or http://localhost:8908)")
    p.add_argument("--api-key", default=os.environ.get("GATA_API_KEY"),
                   help="API key (default: GATA_API_KEY)")
    p.add_argument("--dry-run", action="store_true",
                   help="show what would be created and uploaded without changing anything")
    args = p.parse_args(argv)
    if not args.api_key:
        p.error("no API key: pass --api-key or set GATA_API_KEY")
    return args


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    client = GataClient(args.url, args.api_key)

    # Resolve the files before touching the server, so a typo in a path does not leave behind
    # a new, empty customer and project.
    files = collect_files(args.upload_files, args.upload_list, args.recursive)
    if (args.upload_files or args.upload_list) and not files:
        print("error: no files to upload", file=sys.stderr)
        return 2

    try:
        customer = find_or_create_customer(client, args.customer, args.customer_descr, args.dry_run)
        project = find_or_create_project(client, customer and customer["id"], args.prj, args.prj_descr,
                                         args.dry_run)
    except (ApiError, OSError) as e:
        print(f"error: {e}", file=sys.stderr)
        return 1

    if not files:
        return 0
    if args.dry_run:
        print(f"\nWould upload {len(files)} file(s):")
        for f in files:
            print(f"  {f}  ({f.stat().st_size:,} bytes)")
        return 0

    print(f"\nUploading {len(files)} file(s) to project {project['id']}")
    failures = 0
    for i, f in enumerate(files, 1):
        prefix = f"[{i}/{len(files)}] {f.name}"
        try:
            result = client.upload(project["id"], f, args.increment_run).json()
        except (ApiError, OSError) as e:
            failures += 1
            print(f"{prefix}: FAILED {e}")
            continue
        # Actions: CREATED, NEW_VERSION, NEW_RUN, EXISTING, RETRIGGERED, IN_PROGRESS.
        print(f"{prefix}: {result['action']}  document={result['documentId']}  "
              f"v{result['versionNo']} r{result['runNo']}  run={result['runId']}")

    print(f"\nDone: {len(files) - failures} succeeded, {failures} failed")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
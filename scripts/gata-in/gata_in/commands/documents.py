"""
gata-in documents upload

    gata-in documents upload --set peterbilt --dry-run
    gata-in documents upload --customer "Peterbilt Trucks" --project "Service Manuals" --files "D:/manuals/*.pdf"
    gata-in documents upload --customer "Peterbilt Trucks" --project "Service Manuals" --files D:/manuals --recursive

Finds the customer and project by name (case-insensitively), creates them when missing, then uploads
each file. An upload set in the config file ([uploads.NAME]) gives the same values a name; options
on the command line override the set's.
"""

from __future__ import annotations

import glob
from argparse import Namespace
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from ..client import ApiError, GataClient, path
from ..output import paint, warn
from ..registry import Arg, Context, UsageError, command

# Extensions in gata_doctypes. Used only when expanding a directory, so a folder of mixed files
# does not send files the server would reject anyway. Files named explicitly are always sent and
# the server decides.
SUPPORTED_EXTENSIONS = frozenset({
    ".pdf", ".png", ".jpg", ".jpeg", ".doc", ".docx", ".ppt", ".pptx", ".odt", ".odp", ".rtf", ".epub",
    ".html", ".htm", ".md", ".markdown", ".txt", ".csv", ".tsv", ".xlsx", ".xls",
})

SET_KEYS = {"customer", "customer-descr", "project", "project-descr", "files", "list", "recursive", "increment-run"}


@dataclass(frozen=True)
class UploadRequest:
    customer: str
    customer_descr: str | None
    project: str
    project_descr: str | None
    files: list[str]
    list_file: str | None
    recursive: bool
    increment_run: bool


@command("documents", "upload", "Find or create a customer and project, then upload documents to it",
         Arg("set", "upload set from the config file ([uploads.NAME])", metavar="NAME"),
         Arg("customer", "customer name, matched case-insensitively"),
         Arg("customer-descr", "description, used only when the customer is created"),
         Arg("project", "project name, matched case-insensitively within the customer"),
         Arg("project-descr", "description, used only when the project is created"),
         Arg("files", "files, directories, or glob patterns such as D:/manuals/*.pdf", many=True, metavar="PATH"),
         Arg("list", "text file with one path, directory, or pattern per line (# starts a comment)", metavar="FILE"),
         Arg("recursive", "include subdirectories of a directory or ** pattern", flag=True),
         Arg("increment-run", "start a new run even when the file is unchanged", flag=True),
         Arg("dry-run", "show what would be created and uploaded without changing anything", flag=True))
def upload(ctx: Context, args: Namespace) -> int:
    request = build_request(args, ctx.settings.config.uploads)
    # Resolve the files before touching the server, so a typo in a path does not leave behind a
    # new, empty customer and project.
    files = collect_files(request.files, request.list_file, request.recursive)
    if (request.files or request.list_file) and not files:
        raise UsageError("no files to upload")

    client = ctx.client()
    customer = find_or_create(client, "Customer", "/api/v1/customers", request.customer, request.customer_descr,
                              args.dry_run)
    if customer is None:
        print(f"Project:  would create '{request.project}'")
        project = None
    else:
        project = find_or_create(client, "Project", path("/api/v1/customers/{}/projects", customer["id"]),
                                 request.project, request.project_descr, args.dry_run)

    if not files:
        return 0
    if args.dry_run or project is None:
        print(f"\nWould upload {len(files)} file(s):")
        for f in files:
            print(f"  {f}  ({f.stat().st_size:,} bytes)")
        return 0

    print(f"\nUploading {len(files)} file(s) to project {project['id']}")
    failures = 0
    for i, f in enumerate(files, 1):
        prefix = f"[{i}/{len(files)}] {f.name}"
        try:
            result = client.upload(project["id"], f, request.increment_run).json()
        except (ApiError, OSError) as e:
            failures += 1
            print(paint("red", f"{prefix}: FAILED {e}"))
            continue
        # Actions: CREATED, NEW_VERSION, NEW_RUN, EXISTING, RETRIGGERED, IN_PROGRESS.
        print(f"{prefix}: {result['action']}  document={result['documentId']}  "
              f"v{result['versionNo']} r{result['runNo']}  run={result['runId']}")

    summary = f"\nDone: {len(files) - failures} succeeded, {failures} failed"
    print(paint("green" if not failures else "yellow", summary))
    return 1 if failures else 0


def build_request(args: Namespace, uploads: dict[str, Any]) -> UploadRequest:
    """The set's values, with every option given on the command line taking precedence."""
    preset: dict[str, Any] = {}
    if args.set:
        if args.set not in uploads:
            known = ", ".join(sorted(uploads)) or "none"
            raise UsageError(f"No upload set '{args.set}' in the config file; sets: {known}")
        preset = uploads[args.set]
        if not isinstance(preset, dict):
            raise UsageError(f"[uploads.{args.set}] must be a table")
        unknown = set(preset) - SET_KEYS
        if unknown:
            raise UsageError(f"[uploads.{args.set}]: unknown key(s) {', '.join(sorted(unknown))}; "
                             f"expected {', '.join(sorted(SET_KEYS))}")
        files = preset.get("files", [])
        if isinstance(files, str):
            preset = {**preset, "files": [files]}

    def pick(option: str, key: str) -> Any:
        value = getattr(args, option)
        return value if value not in (None, False, []) else preset.get(key)

    customer, project = pick("customer", "customer"), pick("project", "project")
    if not customer or not project:
        raise UsageError("--customer and --project are required (or --set with both)")
    return UploadRequest(
        customer=customer, customer_descr=pick("customer_descr", "customer-descr"),
        project=project, project_descr=pick("project_descr", "project-descr"),
        files=list(pick("files", "files") or []), list_file=pick("list", "list"),
        recursive=bool(pick("recursive", "recursive")), increment_run=bool(pick("increment_run", "increment-run")))


def find_or_create(client: GataClient, kind: str, base: str, name: str, descr: str | None,
                   dry_run: bool) -> dict[str, Any] | None:
    """The existing record by name, else a new one. The script never changes an existing record."""
    kind = f"{kind}:".ljust(9)  # Customer: / Project:  line up
    found = client.get(path(base, query={"name": name}))
    if found:
        record = found[0]
        print(f"{kind} using existing '{record['name']}' ({record['id']}, {record['objectName']})")
        if descr is not None and (record.get("description") or "") != descr:
            print(f"  note: existing description is {record.get('description')!r}; not changed")
        return record
    if dry_run:
        print(f"{kind} would create '{name}'")
        return None
    body = {k: v for k, v in {"name": name, "description": descr}.items() if v is not None}
    try:
        record = client.post(base, body)
    except ApiError as e:
        # 409: someone created it between the lookup and the create. Use theirs.
        if e.status != 409:
            raise
        record = client.get(path(base, query={"name": name}))[0]
        print(f"{kind} created concurrently, using '{record['name']}' ({record['id']})")
        return record
    print(f"{kind} created '{record['name']}' ({record['id']}, {record['objectName']})")
    return record


def collect_files(items: list[str], list_file: str | None, recursive: bool) -> list[Path]:
    """
    The arguments as a list of files, in the order given, without duplicates. Each item may be a
    file, a directory, or a glob pattern. Patterns are expanded here because cmd.exe and
    PowerShell pass *.pdf through unexpanded, and a quoted pattern behaves the same on every shell.
    """
    raw = list(items)
    if list_file:
        for line in Path(list_file).read_text(encoding="utf-8-sig").splitlines():
            line = line.strip().strip('"')
            if line and not line.startswith("#"):
                raw.append(line)

    files: list[Path] = []
    for item in raw:
        p = Path(item)
        if p.is_dir():
            pattern = "**/*" if recursive else "*"
            files.extend(sorted(f for f in p.glob(pattern) if f.is_file() and f.suffix.lower() in SUPPORTED_EXTENSIONS))
        elif p.is_file():
            files.append(p)
        elif glob.has_magic(item):
            matches = sorted(Path(m) for m in glob.glob(item, recursive=recursive) if Path(m).is_file())
            if not matches:
                warn(f"warning: no files match {item}")
            files.extend(matches)
        else:
            warn(f"warning: not found: {item}")

    unique: dict[Path, None] = {}
    for f in files:
        unique.setdefault(f.resolve(), None)
    return list(unique)


"""Argument types and lookups more than one area uses."""

from __future__ import annotations

import argparse
import re

from ..client import GataClient, GataError, path

_UUID = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")


class NotFound(GataError):
    """A name that matches nothing on the server."""


def uuid_arg(value: str) -> str:
    """argparse type: a run or project id, checked before any request so a typo is a usage error."""
    value = value.strip()
    if not _UUID.match(value):
        raise argparse.ArgumentTypeError(f"'{value}' is not a UUID")
    return value.lower()


def non_negative_int(value: str) -> int:
    try:
        number = int(value)
    except ValueError:
        raise argparse.ArgumentTypeError(f"'{value}' is not a whole number") from None
    if number < 0:
        raise argparse.ArgumentTypeError(f"{number} is negative")
    return number


def int_between(low: int, high: int):
    """argparse type: a whole number from low to high, so a value the server would refuse is a usage error."""

    def parse(value: str) -> int:
        try:
            number = int(value)
        except ValueError:
            raise argparse.ArgumentTypeError(f"'{value}' is not a whole number") from None
        if not low <= number <= high:
            raise argparse.ArgumentTypeError(f"{number} is not between {low} and {high}")
        return number

    parse.__name__ = f"int {low}..{high}"  # argparse names the type in some messages
    return parse


def whole_number(value: str) -> int:
    """argparse type: any whole number, negative included (a seed)."""
    try:
        return int(value)
    except ValueError:
        raise argparse.ArgumentTypeError(f"'{value}' is not a whole number") from None


def slug(text: str) -> str:
    """Lower case, runs of anything but letters and digits as one '-': a file name part from a name."""
    return re.sub(r"[^0-9a-z]+", "-", text.lower()).strip("-") or "x"


def project_ref(value: str) -> str:
    """argparse type for --project: a UUID, or Customer/Project by name (checked against the server later)."""
    value = value.strip()
    if _UUID.match(value):
        return value.lower()
    if "/" not in value or not all(part.strip() for part in value.split("/", 1)):
        raise argparse.ArgumentTypeError(f"'{value}' is neither a project UUID nor Customer/Project")
    return value


def resolve_project(client: GataClient, ref: str) -> tuple[str, str]:
    """
    (project id, label) for a --project value. A name is split at the first '/', so a project
    name may contain slashes but a customer name may not. Names match case-insensitively, the
    way the customers API matches them.
    """
    if _UUID.match(ref):
        return ref, ref
    customer_name, project_name = (part.strip() for part in ref.split("/", 1))
    customers = client.get(path("/api/v1/customers", query={"name": customer_name})) or []
    if not customers:
        raise NotFound(f"No customer named '{customer_name}'")
    customer = customers[0]
    projects = client.get(path("/api/v1/customers/{}/projects", customer["id"], query={"name": project_name})) or []
    if not projects:
        raise NotFound(f"Customer '{customer['name']}' has no project named '{project_name}'")
    project = projects[0]
    return project["id"], f"{customer['name']}/{project['name']}"

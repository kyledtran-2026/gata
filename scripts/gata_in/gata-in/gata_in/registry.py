"""
The one list of commands. main.py builds argparse from it and menu.py builds the menu from it,
so a command registered here is reachable both ways with no code of its own in either.

A command module registers its commands at import:

    @command("runs", "retrigger", "Continue failed runs from the step that failed",
             Arg("run-id", "run to retrigger", positional=True, many=True, picker="run"),
             Arg("wait", "wait until each run finishes", flag=True))
    def retrigger(ctx: Context, args: Namespace) -> int: ...
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass, field
from typing import Any, Callable

from .client import GataClient
from .config import Settings


@dataclass(frozen=True)
class Area:
    name: str
    title: str  # shown in the menu and in `gata-in --help`


# Menu order. An area shows up only once a command is registered in it.
AREAS: tuple[Area, ...] = (
    Area("documents", "Upload documents"),
    Area("runs", "Look at, retrigger and refresh runs"),
    Area("pipeline", "Watch the pipeline and fill gaps"),
    Area("questions", "Preview, sample and export generated questions"),
    Area("search", "Evaluate retrieval"),
    Area("llm", "Replay recorded model failures"),
    Area("keys", "Create API and release signing keys"),
    Area("config", "Show the CLI's settings"),
)


@dataclass(frozen=True)
class Arg:
    """
    One argument. The same description drives argparse and the menu's prompt, which is why it
    is a small record of its own rather than argparse calls in each command.

    name        option name without dashes ("project-id"); the positional's name if positional
    flag        a yes/no switch (store_true)
    many        one or more values; an option may also be repeated
    picker      menu hint: "project" or "run" offers a list from the server instead of a bare prompt
    aliases     other option names, without dashes, that mean the same ("project-id" for "project")
    """

    name: str
    help: str
    required: bool = False
    default: Any = None
    type: Callable[[str], Any] = str
    choices: tuple[str, ...] | None = None
    flag: bool = False
    many: bool = False
    positional: bool = False
    picker: str | None = None
    metavar: str | None = None
    aliases: tuple[str, ...] = ()

    @property
    def dest(self) -> str:
        return self.name.replace("-", "_")

    @property
    def option(self) -> str:
        return self.name if self.positional else f"--{self.name}"

    def add_to(self, parser: argparse.ArgumentParser) -> None:
        if self.flag:
            parser.add_argument(self.option, *self._aliases(), dest=self.dest, action="store_true", help=self.help)
            return
        help_text = self.help if self.default is None else f"{self.help} (default: {self.default})"
        kwargs: dict[str, Any] = {"help": help_text, "type": self.type, "metavar": self.metavar}
        if self.choices:
            kwargs["choices"] = self.choices
            kwargs["metavar"] = self.metavar or "{" + ",".join(self.choices) + "}"
        if self.positional:
            kwargs["nargs"] = "+" if self.many else None
            parser.add_argument(self.dest, **kwargs)
            return
        kwargs.update(dest=self.dest, required=self.required, default=self.default)
        if self.many:
            # --files a b and --files a --files b both work: bash expands *.pdf into many words.
            kwargs.update(action="extend", nargs="+")
        parser.add_argument(self.option, *self._aliases(), **kwargs)

    def _aliases(self) -> list[str]:
        return [f"--{a}" for a in self.aliases]


@dataclass(frozen=True)
class Command:
    area: str
    name: str
    help: str
    args: tuple[Arg, ...]
    run: Callable[["Context", argparse.Namespace], int | None]
    needs_server: bool = True


class UsageError(Exception):
    """Arguments that argparse accepts one by one but that do not fit together; exit code 2."""


_COMMANDS: list[Command] = []


def command(area: str, name: str, help: str, *args: Arg, needs_server: bool = True):
    if area not in {a.name for a in AREAS}:
        raise ValueError(f"Unknown area {area}")

    def register(fn: Callable[["Context", argparse.Namespace], int | None]):
        if any(c.area == area and c.name == name for c in _COMMANDS):
            raise ValueError(f"{area} {name} is registered twice")
        _COMMANDS.append(Command(area, name, help, args, fn, needs_server))
        return fn

    return register


def commands_in(area: str) -> list[Command]:
    return [c for c in _COMMANDS if c.area == area]


def areas() -> list[Area]:
    """Areas that have at least one command, in menu order."""
    return [a for a in AREAS if commands_in(a.name)]


def find(area: str, name: str) -> Command:
    return next(c for c in _COMMANDS if c.area == area and c.name == name)


@dataclass
class Context:
    """What a command gets besides its arguments: the resolved settings and a client made on first use."""

    settings: Settings
    _client: GataClient | None = field(default=None, repr=False)

    def client(self) -> GataClient:
        # Made lazily so commands that never call the server (keys, config) need no API key.
        if self._client is None:
            self._client = GataClient(self.settings.base_url.value, self.settings.require_api_key())
        return self._client

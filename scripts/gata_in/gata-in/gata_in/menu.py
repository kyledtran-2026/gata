"""
The menu `gata-in` opens when run without arguments in a terminal: pick an area, then an action,
then answer a prompt per argument. Everything here is read from the command registry, so a command
added there shows up in the menu with no code of its own.

Before a command runs, the menu prints the command line that does the same, so anything done here
can be repeated, scripted or pasted into the runbook. The API key is never part of that line.

Keys: a number picks, q (or Ctrl-C) goes back a level, and at the top q, Ctrl-C or end of input
(Ctrl-Z Enter on Windows, Ctrl-D elsewhere) leaves. Inside an argument prompt Ctrl-C cancels the
command and returns to the area's actions. Ctrl-C while a command runs (pipeline watch, a --wait)
stops it and returns to the menu; runs on the server keep going.
"""

from __future__ import annotations

import argparse
import re
from typing import Any, Callable, Sequence

from .client import GataError, path
from .config import ConfigError
from .output import err, paint, warn
from .registry import Arg, Command, Context, UsageError, areas, commands_in

PICK_LIMIT = 30  # rows a picker lists; anything older is typed


class Back(Exception):
    """Leave the current level: q, Ctrl-C, or end of input inside a prompt."""


class Quit(Exception):
    """Leave the menu."""


def quote(token: str) -> str:
    """
    A token as both PowerShell and bash read it: bare when it is plain, else in double quotes.
    Values here are ids, numbers, names and paths, so double quotes with inner quotes escaped do.
    """
    if token and re.fullmatch(r"[A-Za-z0-9_./:@%+=,\\-]+", token):
        return token
    return '"' + token.replace('"', '\\"') + '"'


class Menu:

    def __init__(self, parser: argparse.ArgumentParser, ctx: Context, prog: str,
                 global_args: Sequence[str] = (), input_fn: Callable[[str], str] = input,
                 run_command: Callable[[Command, Context, argparse.Namespace], int] | None = None):
        self.parser = parser
        self.ctx = ctx
        self.prog = prog
        self.global_args = list(global_args)  # --profile, --base-url given at start; never --api-key
        self.input = input_fn
        self.run_command = run_command or (lambda cmd, c, ns: cmd.run(c, ns) or 0)

    # ------------------------------------------------------------------ levels

    def run(self, start_area: str | None = None) -> int:
        s = self.ctx.settings
        print(paint("bold", f"{self.prog}") + f"  {s.base_url.value}  (profile {s.profile.value})")
        area = start_area
        try:
            while True:
                if area is None:
                    area = self._choose("Area", [(a.name, a.title) for a in areas()], top=True)
                try:
                    self._area(area)
                except Back:
                    area = None
        except Quit:
            return 0

    def _area(self, area: str) -> None:
        commands = commands_in(area)
        while True:
            name = self._choose(f"{area}: action", [(c.name, c.help) for c in commands])
            cmd = next(c for c in commands if c.name == name)
            try:
                argv = self.collect(cmd)
            except Back:
                print(paint("dim", "cancelled"))
                continue
            self._execute(cmd, argv)

    def _choose(self, title: str, options: list[tuple[str, str]], top: bool = False) -> str:
        print()
        width = max(len(name) for name, _ in options)
        for i, (name, text) in enumerate(options, 1):
            print(f"  {i:>2}  {name:<{width}}  {paint('dim', text)}")
        print(f"   q  {'quit' if top else 'back'}")
        while True:
            answer = self._ask(f"{title}> ", top=top).strip().lower()
            if answer == "q":
                raise Quit if top else Back
            if answer.isdigit() and 1 <= int(answer) <= len(options):
                return options[int(answer) - 1][0]
            match = [n for n, _ in options if n == answer]
            if match:
                return match[0]
            warn(f"Pick 1 to {len(options)}, or q")

    def _ask(self, prompt: str, top: bool = False) -> str:
        try:
            return self.input(prompt)
        except (KeyboardInterrupt, EOFError):
            print()
            raise Quit if top else Back

    # ------------------------------------------------------------------ arguments

    def collect(self, cmd: Command) -> list[str]:
        """The arguments after `<area> <action>`, one prompt per Arg."""
        print(paint("cyan", f"\n{cmd.area} {cmd.name}: {cmd.help}") + paint("dim", "  (Ctrl-C cancels)"))
        argv: list[str] = []
        for arg in cmd.args:
            argv += self._arg(arg)
        return argv

    def _arg(self, arg: Arg) -> list[str]:
        if arg.flag:
            return [arg.option] if self._yes_no(f"{arg.help}?") else []
        required = arg.positional or arg.required
        values = self._pick(arg) if arg.picker else None
        if values is None:
            if arg.choices:
                values = [self._choice(arg)]
            elif arg.many:
                values = self._many(arg, required)
            else:
                values = self._single(arg, required)
        values = [v for v in values if v not in (None, "")]
        if not values:
            return []
        return values if arg.positional else [arg.option, *values]

    def _label(self, arg: Arg) -> str:
        return f"{arg.name} ({arg.help})"

    def _single(self, arg: Arg, required: bool) -> list[str]:
        hint = f" [{arg.default}]" if arg.default is not None else ("" if required else " [skip]")
        while True:
            answer = self._ask(f"  {self._label(arg)}{hint}: ").strip()
            if not answer:
                if required:
                    warn("  required")
                    continue
                return []  # the default applies; leaving it off keeps the command line short
            if self._valid(arg, answer):
                return [answer]

    def _many(self, arg: Arg, required: bool) -> list[str]:
        print(f"  {self._label(arg)}: one per line, empty line to finish")
        values: list[str] = []
        while True:
            answer = self._ask("    > ").strip().strip('"')
            if not answer:
                if required and not values:
                    warn("  at least one is required")
                    continue
                return values
            if self._valid(arg, answer):
                values.append(answer)

    def _choice(self, arg: Arg) -> str:
        choices = list(arg.choices or ())
        for i, c in enumerate(choices, 1):
            print(f"    {i}  {c}" + (paint("dim", "  (default)") if c == arg.default else ""))
        while True:
            answer = self._ask(f"  {self._label(arg)} [{arg.default or 'skip'}]: ").strip()
            if not answer:
                return ""
            if answer.isdigit() and 1 <= int(answer) <= len(choices):
                return choices[int(answer) - 1]
            typed = next((c for c in choices if c.lower() == answer.lower()), None)
            if typed is not None:
                return typed
            warn(f"  pick 1 to {len(choices)}")

    def _yes_no(self, question: str) -> bool:
        while True:
            answer = self._ask(f"  {question} [y/N]: ").strip().lower()
            if answer in ("", "n", "no"):
                return False
            if answer in ("y", "yes"):
                return True

    def _valid(self, arg: Arg, value: str) -> bool:
        try:
            arg.type(value)
            return True
        except (argparse.ArgumentTypeError, ValueError) as e:
            warn(f"  {e}")
            return False

    # ------------------------------------------------------------------ pickers

    def _pick(self, arg: Arg) -> list[str] | None:
        """Values chosen from a server list, or None to fall back to typing them."""
        try:
            if arg.picker == "project":
                return self._pick_project(arg)
            if arg.picker in ("run", "failed-run"):
                return self._pick_runs(arg, failed_only=arg.picker == "failed-run")
        except (GataError, ConfigError) as e:
            warn(f"  cannot list from the server ({e}); type it instead")
        return None

    def _pick_project(self, arg: Arg) -> list[str] | None:
        client = self.ctx.client()
        if not (arg.positional or arg.required) and not self._yes_no(f"limit to one project ({arg.help})"):
            return []
        customers = client.get("/api/v1/customers") or []
        if not customers:
            return None
        customer = customers[0] if len(customers) == 1 else self._pick_row(
            "customer", [c["name"] for c in customers], customers)
        if customer is None:
            return None
        projects = client.get(path("/api/v1/customers/{}/projects", customer["id"])) or []
        if not projects:
            warn(f"  {customer['name']} has no projects")
            return None
        project = self._pick_row("project", [f"{customer['name']}/{p['name']}" for p in projects], projects)
        if project is None:
            return None
        # By name, so the printed command line reads well and still works after a database reset
        # with the same names; by id when the customer name has a '/' the name form cannot carry.
        if "/" in customer["name"]:
            return [project["id"]]
        return [f"{customer['name']}/{project['name']}"]

    def _pick_runs(self, arg: Arg, failed_only: bool) -> list[str] | None:
        states = ["FAILED"] if failed_only else None
        runs = self.ctx.client().get(path("/api/v1/pipeline/runs",
                                          query={"state": states, "latest": True, "limit": PICK_LIMIT})) or []
        if not runs:
            print(paint("dim", f"  no {'failed ' if failed_only else ''}runs to list"))
            return None
        print()
        for i, r in enumerate(runs, 1):
            print(f"  {i:>2}  {r.get('state', ''):<20} {r.get('step')} {r.get('stepCode', ''):<20} "
                  f"{r.get('document', '')}  {paint('dim', r.get('runId', ''))}")
        while True:
            answer = self._ask(f"  {arg.name}: numbers (1,3 or 2-5), t to type ids: ").strip().lower()
            if answer == "t":
                return None
            picked = _numbers(answer, len(runs))
            if picked and (arg.many or len(picked) == 1):
                return [runs[i - 1]["runId"] for i in picked]
            warn(f"  pick {'one or more of' if arg.many else 'one of'} 1 to {len(runs)}, or t")

    def _pick_row(self, what: str, labels: list[str], rows: list[dict[str, Any]]) -> dict[str, Any] | None:
        print()
        for i, label in enumerate(labels, 1):
            print(f"  {i:>2}  {label}")
        while True:
            answer = self._ask(f"  {what} number, t to type: ").strip().lower()
            if answer == "t":
                return None
            if answer.isdigit() and 1 <= int(answer) <= len(rows):
                return rows[int(answer) - 1]
            warn(f"  pick 1 to {len(rows)}, or t")

    # ------------------------------------------------------------------ running

    def _execute(self, cmd: Command, argv: list[str]) -> None:
        full = [cmd.area, cmd.name, *argv]
        print()
        print(paint("bold", "$ " + " ".join([self.prog, *map(quote, self.global_args), *map(quote, full)])))
        try:
            ns = self.parser.parse_args([*self.global_args, *full])
        except SystemExit:
            return  # argparse printed why; the prompts check values, so this is rare
        try:
            code = self.run_command(cmd, self.ctx, ns)
        except KeyboardInterrupt:
            print()
            warn("stopped; runs already requested keep going on the server")
            code = 130
        except (ConfigError, UsageError) as e:
            err(f"{self.prog}: {e}")
            code = 2
        except GataError as e:
            err(f"{self.prog}: {e}")
            code = 1
        print(paint("green" if code == 0 else "yellow", f"\n(exit {code})"))
        try:
            self.input("Enter to return to the menu ")
        except (KeyboardInterrupt, EOFError):
            print()


def _numbers(answer: str, highest: int) -> list[int]:
    """1,3 and 2-5 into [1, 3] and [2, 3, 4, 5]; [] for anything else or out of range."""
    picked: list[int] = []
    for part in answer.replace(" ", "").split(","):
        bounds = part.split("-")
        if not all(b.isdigit() for b in bounds) or len(bounds) > 2:
            return []
        low, high = int(bounds[0]), int(bounds[-1])
        if not 1 <= low <= high <= highest:
            return []
        picked += [n for n in range(low, high + 1) if n not in picked]
    return picked

"""
Entry point: `gata-in <area> <action> [options]`.

Global options (--base-url, --api-key, --profile, --no-color) are accepted before or after the
area and action, so `gata-in --profile govcloud runs status X` and `gata-in runs status X --profile
govcloud` mean the same.

Exit codes: 0 success, 1 a failed operation (an API error, a failed run), 2 a usage or
configuration error, 130 interrupted.
"""

from __future__ import annotations

import argparse
import sys

if sys.version_info < (3, 11):  # tomllib; checked before anything imports it
    sys.exit(f"gata-in needs Python 3.11 or later; this is {sys.version.split()[0]}")

from . import commands  # noqa: F401  registers every command
from .client import GataError
from .config import ConfigError, Overrides, load_config, resolve
from .output import err, init_console
from .registry import Context, areas, commands_in

PROG = "gata-in"


def _global_options() -> argparse.ArgumentParser:
    # default=SUPPRESS: an option given before the area is not reset to None by the same option
    # being absent after the action, since each subparser gets these options too.
    common = argparse.ArgumentParser(add_help=False)
    group = common.add_argument_group("connection")
    group.add_argument("--base-url", default=argparse.SUPPRESS, help="GATA-IN URL (GATA_BASE_URL, profile)")
    group.add_argument("--api-key", default=argparse.SUPPRESS, help="API key (GATA_API_KEY, profile)")
    group.add_argument("--profile", default=argparse.SUPPRESS, help="profile in the config file (GATA_PROFILE)")
    group.add_argument("--no-color", action="store_true", default=argparse.SUPPRESS, help="plain output")
    return common


def build_parser() -> argparse.ArgumentParser:
    common = _global_options()
    parser = argparse.ArgumentParser(
        prog=PROG, parents=[common],
        description="GATA-IN command-line tool. Run without arguments for a menu.",
        epilog="Settings: flag, then environment variable, then the profile in the config file "
               "(gata-in config show says which applies).")
    area_parsers = parser.add_subparsers(dest="area", metavar="<area>", title="areas")
    for area in areas():
        area_parser = area_parsers.add_parser(area.name, help=area.title, description=area.title,
                                              parents=[common])
        actions = area_parser.add_subparsers(dest="action", metavar="<action>", title="actions")
        for cmd in commands_in(area.name):
            p = actions.add_parser(cmd.name, help=cmd.help, description=cmd.help, parents=[common])
            for arg in cmd.args:
                arg.add_to(p)
            p.set_defaults(command=cmd)
        area_parser.set_defaults(area_parser=area_parser)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    init_console(no_color=getattr(args, "no_color", False))

    if args.area is None:
        # The menu (stage 4) opens here; until then, the list of areas.
        parser.print_help()
        return 0
    if getattr(args, "command", None) is None:
        args.area_parser.print_help()
        return 2

    try:
        config = load_config()
        settings = resolve(Overrides(base_url=getattr(args, "base_url", None),
                                     api_key=getattr(args, "api_key", None),
                                     profile=getattr(args, "profile", None)), config)
        return run(args.command, Context(settings), args)
    except ConfigError as e:
        err(f"gata-in: {e}")
        return 2
    except GataError as e:
        err(f"gata-in: {e}")
        return 1
    except KeyboardInterrupt:
        print(file=sys.stderr)
        return 130


def run(cmd, ctx: Context, args: argparse.Namespace) -> int:
    result = cmd.run(ctx, args)
    return 0 if result is None else int(result)


if __name__ == "__main__":
    sys.exit(main())

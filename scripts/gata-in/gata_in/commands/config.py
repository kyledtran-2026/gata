"""gata-in config show: which server, key and profile a command would use, and why."""

from __future__ import annotations

from argparse import Namespace

from ..client import GataError
from ..config import mask
from ..output import paint, table
from ..registry import Arg, Context, command


@command("config", "show", "Show the resolved settings and where each comes from",
         Arg("check", "also call GATA-IN with the key to confirm both work", flag=True),
         needs_server=False)
def show(ctx: Context, args: Namespace) -> int:
    s = ctx.settings
    cfg = s.config
    file_state = (str(cfg.path) if cfg.exists
                  else "none; built-in defaults apply (looked in " + " and ".join(map(str, cfg.searched)) + ")")
    rows = [
        ["profile", s.profile.value, s.profile.source],
        ["base-url", s.base_url.value, s.base_url.source],
        ["api-key", mask(s.api_key.value) or "(none)", s.api_key.source],
        ["config file", file_state, cfg.source],
    ]
    if cfg.exists:
        rows.append(["profiles", ", ".join(sorted(cfg.profiles)) or "(none)", ""])
        rows.append(["upload sets", ", ".join(sorted(cfg.uploads)) or "(none)", ""])
    print(table(["Setting", "Value", "From"], rows))

    if not args.check:
        return 0
    print()
    try:
        # Any authenticated read will do; the customer list is small and every key level may read it.
        customers = ctx.client().get("/api/v1/customers")
    except GataError as e:
        print(paint("red", f"Check failed: {e}"))
        return 1
    print(paint("green", f"Check OK: {s.base_url.value} answered, {len(customers or [])} customer(s) visible"))
    return 0


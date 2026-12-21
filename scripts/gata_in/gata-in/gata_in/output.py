"""
Terminal output that looks the same in Windows Terminal, the old Windows console and a Linux shell.

Colors are ANSI codes. Windows 10 and later understand them once virtual terminal processing is
switched on for the console, which init_console does; when that fails (output redirected, a very
old console) colors are simply off. NO_COLOR (https://no-color.org) and --no-color turn them off too.
"""

from __future__ import annotations

import os
import sys
from typing import Any, Sequence

_COLORS = {"red": 31, "green": 32, "yellow": 33, "blue": 34, "cyan": 36, "bold": 1, "dim": 2}
_color_enabled = False


def init_console(no_color: bool = False) -> None:
    """
    UTF-8 output, so document names with non-ASCII characters print instead of raising
    UnicodeEncodeError on a cp1252 console, and colors where the terminal supports them.
    """
    global _color_enabled
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure:
            reconfigure(encoding="utf-8", errors="replace")
    _color_enabled = (not no_color and "NO_COLOR" not in os.environ
                      and sys.stdout.isatty() and _enable_vt_mode())


def _enable_vt_mode() -> bool:
    if sys.platform != "win32":
        return True
    try:
        import ctypes
        from ctypes import wintypes

        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        handle = kernel32.GetStdHandle(-11)  # STD_OUTPUT_HANDLE
        mode = wintypes.DWORD()
        if not kernel32.GetConsoleMode(handle, ctypes.byref(mode)):
            return False
        enable_virtual_terminal_processing = 0x0004
        return bool(kernel32.SetConsoleMode(handle, mode.value | enable_virtual_terminal_processing))
    except (OSError, AttributeError):
        return False


def color_enabled() -> bool:
    return _color_enabled


def paint(color: str, text: str) -> str:
    return f"\033[{_COLORS[color]}m{text}\033[0m" if _color_enabled else text


def clear_screen() -> None:
    """ANSI clear and home, instead of running clear or cls."""
    if _color_enabled:
        sys.stdout.write("\033[2J\033[H")
        sys.stdout.flush()


def err(message: str) -> None:
    print(paint("red", message), file=sys.stderr)


def warn(message: str) -> None:
    print(paint("yellow", message), file=sys.stderr)


def table(headers: Sequence[str], rows: Sequence[Sequence[Any]]) -> str:
    """
    Columns as wide as their content. A column whose values are all numbers is right-aligned,
    the rest left-aligned. None prints as empty. Returned as a string so tests can compare it.
    """
    cells = [["" if v is None else str(v) for v in row] for row in rows]
    widths = [max(map(len, column)) for column in zip(headers, *cells)]
    numeric = [all(isinstance(row[i], (int, float)) and not isinstance(row[i], bool)
                   for row in rows if row[i] is not None) and any(row[i] is not None for row in rows)
               for i in range(len(headers))]
    lines = []
    for line in [list(headers), ["-" * len(h) for h in headers], *cells]:
        lines.append(" ".join(c.rjust(w) if n else c.ljust(w)
                              for c, w, n in zip(line, widths, numeric)).rstrip())
    return "\n".join(lines)


def seconds(value: float | int | None) -> str:
    """59s -> 0m59s, 3725 -> 1h02m; negative values keep their sign (a lease already expired)."""
    if value is None:
        return ""
    minutes, sec = divmod(abs(int(value)), 60)
    hours, minutes = divmod(minutes, 60)
    text = f"{hours}h{minutes:02}m" if hours else f"{minutes}m{sec:02}s"
    return "-" + text if value < 0 else text

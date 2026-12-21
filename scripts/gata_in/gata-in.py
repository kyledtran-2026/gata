#!/usr/bin/env python3
"""
Runs gata-in from the repository without installing it:

    python scripts/gata-in.py --help          (Windows: py scripts\\gata-in.py --help)

`pipx install -e scripts/gata-in` puts the same tool on the PATH as `gata-in`.
"""

import sys
from pathlib import Path

if sys.version_info < (3, 11):
    sys.exit(f"gata-in needs Python 3.11 or later; this is {sys.version.split()[0]}")

sys.path.insert(0, str(Path(__file__).resolve().parent / "gata-in"))

from gata_in.main import main  # noqa: E402  after the path is set

sys.exit(main())

#!/usr/bin/env bash
# Uploads the AWE manuals to GATA. Extra arguments are passed through, for example:
#   ./upload-awe.sh --dry-run
#   ./upload-awe.sh --increment-run
set -euo pipefail

# Keep a key already set in the environment; fall back to the development key.
export GATA_API_KEY="${GATA_API_KEY:-change-me}"
# export GATA_URL=http://localhost:8908

# gata_upload.py sits next to this script, wherever it is run from.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Adjust for the machine: /mnt/d/... under WSL, /d/... under Git Bash.
MANUALS="/mnt/d/Peaxy/AWE/manuals"

# The pattern is quoted so the Python script expands it instead of bash. That avoids
# "argument list too long" on large folders and a literal '*.pdf' when nothing matches.
exec python3 "$SCRIPT_DIR/gata_upload.py" \
    --customer "US Navy" --customer-descr "United States Navy" \
    --prj "AWE Manuals" \
    --upload-files "$MANUALS/*.pdf" \
    "$@"

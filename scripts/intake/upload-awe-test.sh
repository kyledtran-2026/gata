#!/usr/bin/env bash
# Uploads two of the AWE manuals to GATA, for tests. Extra arguments are passed through, for example:
#   ./upload-awe-test.sh --dry-run
#   ./upload-awe-test.sh --increment-run
set -euo pipefail

# Keep a key already set in the environment; fall back to the development key.
export GATA_API_KEY="${GATA_API_KEY:-change-me}"
# export GATA_URL=http://localhost:8908

# gata_upload.py sits next to this script, wherever it is run from.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Adjust for the machine: /mnt/d/... under WSL, /d/... under Git Bash.
MANUALS="/mnt/d/Peaxy/AWE/manuals"

exec python3 "$SCRIPT_DIR/gata_upload.py" \
    --customer "US Navy" --customer-descr "United States Navy" \
    --prj "AWE Manuals" \
    --upload-files "$MANUALS/sg818-sz-mmm-010.pdf" "$MANUALS/sg818-sz-mmm-040.pdf" \
    "$@"

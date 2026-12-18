#!/usr/bin/env bash
# Uploads the AWE manuals to GATA. Extra arguments are passed through, for example:
#   ./upload-awe.sh --dry-run
#   ./upload-awe.sh --increment-run
set -euo pipefail

# Keep a key already set in the environment; fall back to the development key.
if [[ -z "${GATA_API_KEY:-}" ]]; then
  export GATA_API_KEY='change-me'
fi
# export GATA_URL='http://localhost:8908'

# gata_upload.py sits next to this script, wherever it is run from.
script="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/gata_upload.py"

# The pattern is quoted so the Python script expands it, the same way on every shell.
python "$script" \
    --customer 'US Navy' --customer-descr 'United States Navy' \
    --prj 'AWE Manuals' \
    --upload-files 'D:\Peaxy\AWE\manuals\sg818-sz-mmm-010.pdf' \
    "$@"
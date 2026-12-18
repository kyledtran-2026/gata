# Uploads the AWE manuals to GATA. Extra arguments are passed through, for example:
#   .\upload-awe.ps1 --dry-run
#   .\upload-awe.ps1 --increment-run
$ErrorActionPreference = 'Stop'

# Keep a key already set in the environment; fall back to the development key.
if (-not $env:GATA_API_KEY) { $env:GATA_API_KEY = 'change-me' }
# $env:GATA_URL = 'http://localhost:8908'

# gata_upload.py sits next to this script, wherever it is run from.
$script = Join-Path $PSScriptRoot 'gata_upload.py'

# The pattern is quoted so the Python script expands it, the same way on every shell.
python $script `
    --customer 'US Navy' --customer-descr 'United States Navy' `
    --prj 'AWE Manuals' `
    --upload-files 'D:\Peaxy\AWE\manuals\sg818-sz-mmm-010.pdf' 'D:\Peaxy\AWE\manuals\sg818-sz-mmm-040.pdf' `
    @args

exit $LASTEXITCODE
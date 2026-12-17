#!/usr/bin/env bash
# Creates a new GATA platform key and prints it with the line to put in deploy/.env.
#
# A platform key reaches everything in its deployment. Configure its hash, not the key:
#
#     GATA_API_KEYS=sha256:<hex>
#
# Give the key itself only to the operators and scripts that need it, through a password manager
# or secrets store. Platform keys start with gpk_, stored customer and project keys with gak_ and
# sync keys with gsk_, so a leaked key says what kind it is.
#
# To rotate: add the new sha256: entry next to the old one (comma-separated), deploy, move the
# operators to the new key, remove the old entry, deploy again.
#
# Usage:
#   ./scripts/new-api-key.sh
set -euo pipefail

if (($# > 0)); then
    # The header comment is the help text.
    sed -n '2,/^set /s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"
    [[ $1 == -h || $1 == --help ]] && exit 0 || exit 2
fi

# 32 random bytes, base64url without padding: the same strength as stored keys.
key="gpk_$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n')"

# SHA-256 of the key's UTF-8 bytes, lowercase hex: what ApiKeyProperties compares against.
# printf, not echo: a trailing newline would change the hash.
hex=$(printf '%s' "$key" | sha256sum | cut -d ' ' -f 1)

cat <<TEXT

Platform key (give to operators; shown only now):
  $key

deploy/.env entry (add to GATA_API_KEYS, comma-separated):
  sha256:$hex

TEXT

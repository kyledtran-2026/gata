#!/usr/bin/env bash
# Creates the Ed25519 key pair GATA-IN signs release manifests with.
#
# Writes <name>.key (unencrypted PKCS#8 private key) and <name>.pub (X.509 public key) to
# deploy/keys/ and prints the key id that signatures carry. Point gata.release.signing-key and
# gata.release.signing-public-key at the two files; give the .pub file to every GATA-CHAT install
# that should trust releases signed with it.
#
# The private key is not encrypted: GATA reads it at startup without a passphrase. Keep it out
# of git (deploy/keys/ is ignored) and readable only by the account that runs GATA-IN.
#
# Needs openssl 1.1.1 or later. Run from the repository root, or pass --dir.
#
# Usage:
#   ./scripts/new-release-key.sh [--name release-signing] [--dir deploy/keys]
#   ./scripts/new-release-key.sh --name release-signing-2027
set -euo pipefail

usage() { sed -n '2,/^set /s/^# \{0,1\}//p' "${BASH_SOURCE[0]}"; }
die() { printf '%s\n' "$*" >&2; exit 1; }

name=release-signing
dir=deploy/keys
while (($# > 0)); do
    case $1 in
        -h | --help) usage; exit 0 ;;
        --name | --dir) (($# >= 2)) || die "$1 needs a value" ;;
        *) die "Unknown option: $1 (see --help)" ;;
    esac
    case $1 in
        --name) name=$2 ;;
        --dir) dir=$2 ;;
    esac
    shift 2
done

command -v openssl > /dev/null || die "openssl is not on the PATH (sudo apt install openssl)"

mkdir -p "$dir"
key=$dir/$name.key
pub=$dir/$name.pub
if [[ -e $key || -e $pub ]]; then
    # A replaced key would invalidate every install's trust list without anyone noticing.
    die "$key or $pub already exists; choose another --name to rotate keys"
fi

# The umask makes the private key unreadable to others from the moment it exists; the subshell
# keeps it from applying to the public key. chmod covers an openssl that sets its own mode.
(umask 077 && openssl genpkey -algorithm ed25519 -out "$key")
chmod 600 "$key"
openssl pkey -in "$key" -pubout -out "$pub"

# The key id is the first 16 hex characters of the SHA-256 of the DER public key (SigningKeys.keyId).
key_id=$(openssl pkey -pubin -in "$pub" -outform DER | sha256sum | cut -c 1-16)

cat <<TEXT
Private key: $key
Public key:  $pub
Key id:      $key_id

deploy/.env:
  RELEASE_SIGNING_KEY=$key
  RELEASE_SIGNING_PUBLIC_KEY=$pub
TEXT

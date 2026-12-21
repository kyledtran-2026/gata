"""
gata-in keys new-api-key | new-release-key

    gata-in keys new-api-key
    gata-in keys new-release-key
    gata-in keys new-release-key --name release-signing-2027

Neither command calls GATA-IN, so neither needs an API key.
"""

from __future__ import annotations

import base64
import getpass
import hashlib
import os
import shutil
import subprocess
import sys
from argparse import Namespace
from pathlib import Path

from ..client import GataError
from ..registry import Arg, Context, UsageError, command

# Git for Windows ships openssl here; used when openssl is not on the PATH.
GIT_OPENSSL = (Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Git" / "usr" / "bin" / "openssl.exe")


class OpensslError(GataError):
    """openssl is missing or failed; the message holds its stderr."""


# ---------------------------------------------------------------------------- platform key

@command("keys", "new-api-key", "Create a platform API key and the deploy/.env entry for its hash",
         needs_server=False)
def new_api_key(ctx: Context, args: Namespace) -> int:
    """
    A platform key reaches everything in its deployment. Configure its hash, not the key
    (GATA_API_KEYS=sha256:<hex>), and give the key itself only to the operators and scripts that
    need it, through a password manager or secrets store. Platform keys start with gpk_, stored
    customer and project keys with gak_ and sync keys with gsk_, so a leaked key says what it is.

    To rotate: add the new sha256: entry next to the old one (comma-separated), deploy, move the
    operators to the new key, remove the old entry, deploy again.
    """
    key = make_platform_key()
    print()
    print("Platform key (give to operators; shown only now):")
    print(f"  {key}")
    print()
    print("deploy/.env entry (add to GATA_API_KEYS, comma-separated):")
    print(f"  sha256:{key_hash(key)}")
    print()
    return 0


def make_platform_key() -> str:
    """gpk_ and 32 random bytes as base64url without padding: the same strength as stored keys."""
    return "gpk_" + base64.urlsafe_b64encode(os.urandom(32)).rstrip(b"=").decode("ascii")


def key_hash(key: str) -> str:
    """SHA-256 of the key's UTF-8 bytes, lowercase hex: what ApiKeyProperties compares against."""
    return hashlib.sha256(key.encode("utf-8")).hexdigest()


# ---------------------------------------------------------------------------- release signing key

@command("keys", "new-release-key", "Create the Ed25519 key pair GATA-IN signs release manifests with",
         Arg("name", "file name without extension", default="release-signing"),
         Arg("dir", "folder for the key files (run from the repository root)", default="deploy/keys", metavar="DIR"),
         needs_server=False)
def new_release_key(ctx: Context, args: Namespace) -> int:
    """
    Writes <name>.key (unencrypted PKCS#8 private key) and <name>.pub (X.509 public key) and prints
    the key id that signatures carry. Point gata.release.signing-key and signing-public-key at the
    two files; give the .pub file to every GATA-CHAT install that should trust releases signed
    with it. The private key is not encrypted, because GATA reads it at startup without a
    passphrase: keep it out of git (deploy/keys/ is ignored) and readable only by the account that
    runs GATA-IN. The standard library has no Ed25519, so openssl (1.1.1 or later) makes the keys.
    """
    openssl = find_openssl()
    folder = Path(args.dir)
    key, pub = folder / f"{args.name}.key", folder / f"{args.name}.pub"
    if key.exists() or pub.exists():
        # A replaced key would invalidate every install's trust list without anyone noticing.
        raise UsageError(f"{key} or {pub} already exists; choose another --name to rotate keys")
    folder.mkdir(parents=True, exist_ok=True)

    # The private key is restricted before openssl writes it: created empty, locked down, then filled.
    try:
        key.touch()
        restrict_to_owner(key)
        run_openssl(openssl, "genpkey", "-algorithm", "ed25519", "-out", str(key))
        run_openssl(openssl, "pkey", "-in", str(key), "-pubout", "-out", str(pub))
        # Bytes straight from the pipe: subprocess does not re-encode them the way a PowerShell pipe does.
        der = run_openssl(openssl, "pkey", "-pubin", "-in", str(pub), "-outform", "DER")
    except BaseException:
        # Half-made files would block the next attempt with "already exists".
        key.unlink(missing_ok=True)
        pub.unlink(missing_ok=True)
        raise

    print(f"Private key: {key}")
    print(f"Public key:  {pub}")
    print(f"Key id:      {key_id(der)}")
    print()
    print("deploy/.env:")
    print(f"  RELEASE_SIGNING_KEY={key.as_posix()}")
    print(f"  RELEASE_SIGNING_PUBLIC_KEY={pub.as_posix()}")
    return 0


def key_id(public_key_der: bytes) -> str:
    """The first 16 hex characters of the SHA-256 of the DER public key (SigningKeys.keyId)."""
    return hashlib.sha256(public_key_der).hexdigest()[:16]


def find_openssl() -> str:
    found = shutil.which("openssl")
    if found:
        return found
    if sys.platform == "win32" and GIT_OPENSSL.is_file():
        return str(GIT_OPENSSL)
    raise OpensslError("openssl is not on the PATH (Git for Windows has one in C:\\Program Files\\Git\\usr\\bin; "
                       "on Ubuntu: sudo apt install openssl)")


def run_openssl(openssl: str, *args: str) -> bytes:
    done = subprocess.run([openssl, *args], capture_output=True)
    if done.returncode != 0:
        message = done.stderr.decode("utf-8", errors="replace").strip()
        raise OpensslError(f"openssl {args[0]} failed: {message}")
    return done.stdout


def restrict_to_owner(file: Path) -> None:
    """Only the current user may read or write the file."""
    if sys.platform == "win32":
        user = os.environ.get("USERNAME") or getpass.getuser()
        done = subprocess.run(["icacls", str(file), "/inheritance:r", "/grant:r", f"{user}:(R,W)"],
                              capture_output=True)
        if done.returncode != 0:
            raise OpensslError(f"icacls could not restrict {file}: "
                               f"{done.stdout.decode(errors='replace').strip()}")
    else:
        file.chmod(0o600)

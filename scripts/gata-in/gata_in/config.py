"""
Where the CLI's settings come from.

Each setting is resolved in this order, highest first:

1. command-line flag (--base-url, --api-key, --profile)
2. environment variable (GATA_BASE_URL, GATA_API_KEY, GATA_PROFILE)
3. the selected profile in the config file
4. built-in default (http://localhost:8908, profile "local", no key)

Every resolved value keeps where it came from, so `gata-in config show` can say why a command talks
to the server it does. deploy/.env is not read: it holds key hashes, not keys.
"""

from __future__ import annotations

import os
import sys
import tomllib
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Mapping
from urllib.parse import urlsplit

DEFAULT_BASE_URL = "http://localhost:8908"
DEFAULT_PROFILE = "local"

ENV_BASE_URL = "GATA_BASE_URL"
ENV_API_KEY = "GATA_API_KEY"
ENV_PROFILE = "GATA_PROFILE"
ENV_CONFIG = "GATA_IN_CONFIG"

# scripts/gata-in.toml: next to the launcher, found by the launcher and by an editable install
# alike, so a checkout can carry its own settings. Keep it out of git; commit the example instead.
REPO_CONFIG = Path(__file__).resolve().parents[2] / "gata-in.toml"

# Keys a profile may hold. Anything else is a typo (base_url for base-url, say) and is refused
# rather than ignored, because an ignored base-url silently sends commands to localhost.
PROFILE_KEYS = frozenset({"base-url", "api-key"})
TOP_LEVEL_KEYS = frozenset({"default-profile", "profiles", "uploads"})


class ConfigError(Exception):
    """The settings cannot be resolved: a bad config file, an unknown profile, a missing key."""


@dataclass(frozen=True)
class Value:
    """A resolved setting and where it came from, for example "env GATA_BASE_URL"."""

    value: str | None
    source: str


@dataclass(frozen=True)
class Overrides:
    """The global command-line flags; None when the flag was not given."""

    base_url: str | None = None
    api_key: str | None = None
    profile: str | None = None


@dataclass(frozen=True)
class ConfigFile:
    """The parsed config file. path is where it was looked for; exists says whether it was there."""

    path: Path
    exists: bool
    explicit: bool = False  # named by GATA_IN_CONFIG
    source: str = "user config folder"  # how it was found, for `config show`
    searched: tuple[Path, ...] = ()  # every place looked in, when none had a file
    default_profile: str | None = None
    profiles: dict[str, dict[str, str]] = field(default_factory=dict)
    uploads: dict[str, dict[str, Any]] = field(default_factory=dict)


@dataclass(frozen=True)
class Settings:
    profile: Value
    base_url: Value
    api_key: Value
    config: ConfigFile

    def require_api_key(self) -> str:
        """The key, or a ConfigError that names every place one can be set."""
        if self.api_key.value:
            return self.api_key.value
        raise ConfigError(
            f"No API key: pass --api-key, set {ENV_API_KEY}, or set api-key in "
            f"[profiles.{self.profile.value}] of {self.config.path}")


# ---------------------------------------------------------------------------- config file

def default_config_path(env: Mapping[str, str] = os.environ, platform: str = sys.platform) -> Path:
    """%APPDATA%\\gata\\gata-in.toml on Windows, $XDG_CONFIG_HOME/gata/gata-in.toml or ~/.config/gata/gata-in.toml elsewhere."""
    if platform == "win32" and env.get("APPDATA"):
        return Path(env["APPDATA"]) / "gata" / "gata-in.toml"
    base = env.get("XDG_CONFIG_HOME") or str(Path.home() / ".config")
    return Path(base) / "gata" / "gata-in.toml"


def load_config(env: Mapping[str, str] = os.environ, repo_config: Path | None = None) -> ConfigFile:
    """
    The first of: the file GATA_IN_CONFIG names, scripts/gata-in.toml, the user config folder.
    A missing file at the last two is normal (built-in defaults apply); a missing file named by
    GATA_IN_CONFIG is an error, since someone asked for it.
    """
    repo_config = REPO_CONFIG if repo_config is None else repo_config  # read at call time, so tests can patch it
    explicit = env.get(ENV_CONFIG)
    if explicit:
        path = Path(explicit)
        if not path.is_file():
            raise ConfigError(f"{ENV_CONFIG} names {path}, which does not exist")
        return _read(path, explicit=True, source=f"env {ENV_CONFIG}")
    if repo_config.is_file():
        return _read(repo_config, explicit=False, source="scripts folder")
    user = default_config_path(env)
    if user.is_file():
        return _read(user, explicit=False, source="user config folder")
    return ConfigFile(path=user, exists=False, source="none found", searched=(repo_config, user))


def _read(path: Path, explicit: bool, source: str) -> ConfigFile:
    try:
        with path.open("rb") as f:
            data = tomllib.load(f)
    except tomllib.TOMLDecodeError as e:
        raise ConfigError(f"{path}: {e}") from e
    return parse_config(path, data, explicit=explicit, source=source)


def parse_config(path: Path, data: Mapping[str, Any], explicit: bool = False,
                 source: str = "user config folder") -> ConfigFile:
    """Checks the shape of a parsed config file; separate from load_config so tests need no files."""
    unknown = set(data) - TOP_LEVEL_KEYS
    if unknown:
        raise ConfigError(f"{path}: unknown key(s) {', '.join(sorted(unknown))}; "
                          f"expected {', '.join(sorted(TOP_LEVEL_KEYS))}")

    default_profile = data.get("default-profile")
    if default_profile is not None and not isinstance(default_profile, str):
        raise ConfigError(f"{path}: default-profile must be a string")

    profiles: dict[str, dict[str, str]] = {}
    for name, profile in _table(path, data, "profiles").items():
        where = f"[profiles.{name}]"
        if not isinstance(profile, dict):
            raise ConfigError(f"{path}: {where} must be a table")
        bad = set(profile) - PROFILE_KEYS
        if bad:
            raise ConfigError(f"{path}: unknown key(s) {', '.join(sorted(bad))} in {where}; "
                              f"expected {', '.join(sorted(PROFILE_KEYS))}")
        for key, value in profile.items():
            if not isinstance(value, str):
                raise ConfigError(f"{path}: {key} in {where} must be a string")
        profiles[name] = dict(profile)

    # Upload sets are checked by `documents upload`, which knows their keys.
    uploads = {name: dict(u) if isinstance(u, dict) else u for name, u in _table(path, data, "uploads").items()}
    return ConfigFile(path=path, exists=True, explicit=explicit, source=source, default_profile=default_profile, profiles=profiles, uploads=uploads)


def _table(path: Path, data: Mapping[str, Any], key: str) -> dict[str, Any]:
    value = data.get(key, {})
    if not isinstance(value, dict):
        raise ConfigError(f"{path}: [{key}] must be a table")
    return value


# ---------------------------------------------------------------------------- resolution

def resolve(overrides: Overrides, config: ConfigFile, env: Mapping[str, str] = os.environ) -> Settings:
    profile = _resolve_profile(overrides, config, env)
    values = config.profiles.get(profile.value, {})
    where = f"profile {profile.value} ({config.path})"

    base_url = _first(
        (overrides.base_url, "flag --base-url"),
        (env.get(ENV_BASE_URL), f"env {ENV_BASE_URL}"),
        (values.get("base-url"), where),
        (DEFAULT_BASE_URL, "default"))
    _check_url(base_url)

    api_key = _first(
        (overrides.api_key, "flag --api-key"),
        (env.get(ENV_API_KEY), f"env {ENV_API_KEY}"),
        (values.get("api-key"), where),
        (None, "not set"))

    return Settings(profile=profile, base_url=Value(base_url.value.rstrip("/"), base_url.source),
                    api_key=api_key, config=config)


def _resolve_profile(overrides: Overrides, config: ConfigFile, env: Mapping[str, str]) -> Value:
    profile = _first(
        (overrides.profile, "flag --profile"),
        (env.get(ENV_PROFILE), f"env {ENV_PROFILE}"),
        (config.default_profile, f"default-profile ({config.path})"),
        (DEFAULT_PROFILE, "default"))
    # The built-in "local" needs no entry in the file: with no file at all the defaults apply.
    # A profile someone named (flag, environment, default-profile) has to exist.
    if profile.value not in config.profiles and profile.source != "default":
        known = ", ".join(sorted(config.profiles)) or "none"
        where = config.path if config.exists else "the config file (none found)"
        raise ConfigError(f"Unknown profile '{profile.value}' (from {profile.source}); "
                          f"profiles in {where}: {known}")
    return profile


def _first(*candidates: tuple[str | None, str]) -> Value:
    """The first candidate with a non-empty value; an empty environment variable counts as unset."""
    for value, source in candidates:
        if value:
            return Value(value, source)
    value, source = candidates[-1]
    return Value(value, source)


def _check_url(url: Value) -> None:
    parts = urlsplit(url.value or "")
    if parts.scheme not in ("http", "https") or not parts.hostname:
        raise ConfigError(f"Invalid base URL '{url.value}' (from {url.source}); expected http://host:port")


def mask(key: str | None) -> str:
    """Enough of a key to tell two apart, never enough to use: gpk_…3f."""
    if not key:
        return ""
    if len(key) <= 8:
        return "*" * len(key)
    return f"{key[:4]}…{key[-2:]}"

import tempfile
import unittest
from pathlib import Path

from gata_in.config import (ConfigError, ConfigFile, Overrides, default_config_path, load_config, mask,
                             parse_config, resolve)

FILE = Path("gata-in.toml")


def config(**data) -> ConfigFile:
    return parse_config(FILE, data)


TWO_PROFILES = config(**{
    "default-profile": "local",
    "profiles": {
        "local": {"base-url": "http://localhost:8908", "api-key": "change-me"},
        "gov": {"base-url": "https://gov.example/"},
    },
})


class ResolutionOrderTest(unittest.TestCase):

    def test_flag_beats_environment_beats_profile(self):
        env = {"GATA_BASE_URL": "http://env:1", "GATA_API_KEY": "env-key"}
        s = resolve(Overrides(base_url="http://flag:2"), TWO_PROFILES, env)
        self.assertEqual(("http://flag:2", "flag --base-url"), (s.base_url.value, s.base_url.source))
        self.assertEqual(("env-key", "env GATA_API_KEY"), (s.api_key.value, s.api_key.source))

    def test_profile_beats_default(self):
        s = resolve(Overrides(), TWO_PROFILES, {})
        self.assertEqual("http://localhost:8908", s.base_url.value)
        self.assertEqual("change-me", s.api_key.value)
        self.assertIn("profile local", s.api_key.source)

    def test_defaults_without_a_file(self):
        s = resolve(Overrides(), ConfigFile(FILE, exists=False), {})
        self.assertEqual(("local", "default"), (s.profile.value, s.profile.source))
        self.assertEqual(("http://localhost:8908", "default"), (s.base_url.value, s.base_url.source))
        self.assertIsNone(s.api_key.value)

    def test_profile_from_environment_and_trailing_slash_dropped(self):
        s = resolve(Overrides(), TWO_PROFILES, {"GATA_PROFILE": "gov"})
        self.assertEqual("https://gov.example", s.base_url.value)
        self.assertIsNone(s.api_key.value, "gov has no key, and local's key must not leak into it")

    def test_empty_environment_variable_counts_as_unset(self):
        s = resolve(Overrides(), TWO_PROFILES, {"GATA_API_KEY": ""})
        self.assertEqual("change-me", s.api_key.value)


class ErrorsTest(unittest.TestCase):

    def test_unknown_profile_names_the_known_ones(self):
        with self.assertRaises(ConfigError) as e:
            resolve(Overrides(profile="prod"), TWO_PROFILES, {})
        self.assertIn("Unknown profile 'prod' (from flag --profile)", str(e.exception))
        self.assertIn("gov, local", str(e.exception))

    def test_missing_key_says_where_to_set_one(self):
        s = resolve(Overrides(profile="gov"), TWO_PROFILES, {})
        with self.assertRaises(ConfigError) as e:
            s.require_api_key()
        self.assertIn("--api-key", str(e.exception))
        self.assertIn("GATA_API_KEY", str(e.exception))
        self.assertIn("[profiles.gov]", str(e.exception))

    def test_misspelled_profile_key_is_refused(self):
        with self.assertRaises(ConfigError) as e:
            config(profiles={"local": {"base_url": "http://x"}})
        self.assertIn("base_url", str(e.exception))

    def test_unknown_top_level_key_is_refused(self):
        with self.assertRaises(ConfigError):
            config(profile={"local": {}})

    def test_bad_url(self):
        with self.assertRaises(ConfigError) as e:
            resolve(Overrides(base_url="localhost:8908"), TWO_PROFILES, {})
        self.assertIn("flag --base-url", str(e.exception))


class FileTest(unittest.TestCase):

    def test_reads_toml_named_by_environment(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d, "gata-in.toml")
            p.write_text('[profiles.local]\nbase-url = "http://h:1"\n[uploads.peterbilt]\nproject = "P"\n',
                         encoding="utf-8")
            cfg = load_config({"GATA_IN_CONFIG": str(p)})
        self.assertTrue(cfg.exists and cfg.explicit)
        self.assertEqual("http://h:1", cfg.profiles["local"]["base-url"])
        self.assertEqual({"project": "P"}, cfg.uploads["peterbilt"])

    def test_missing_explicit_file_is_an_error_but_missing_default_is_not(self):
        with self.assertRaises(ConfigError):
            load_config({"GATA_IN_CONFIG": "/nonexistent/gata-in.toml"})
        cfg = load_config({"XDG_CONFIG_HOME": "/nonexistent"}, repo_config=Path("/nonexistent/gata-in.toml"))
        self.assertFalse(cfg.exists)
        self.assertEqual(2, len(cfg.searched))

    def test_scripts_folder_beats_user_folder_and_environment_beats_both(self):
        with tempfile.TemporaryDirectory() as d:
            repo, user, env_file = Path(d, "repo.toml"), Path(d, "gata", "gata-in.toml"), Path(d, "env.toml")
            user.parent.mkdir()
            for f, url in ((repo, "http://repo:1"), (user, "http://user:1"), (env_file, "http://env:1")):
                f.write_text(f'[profiles.local]\nbase-url = "{url}"\n', encoding="utf-8")
            only_user = load_config({"XDG_CONFIG_HOME": d}, repo_config=Path(d, "missing.toml"))
            repo_wins = load_config({"XDG_CONFIG_HOME": d}, repo_config=repo)
            env_wins = load_config({"XDG_CONFIG_HOME": d, "GATA_IN_CONFIG": str(env_file)}, repo_config=repo)
        self.assertEqual(("http://user:1", "user config folder"),
                         (only_user.profiles["local"]["base-url"], only_user.source))
        self.assertEqual(("http://repo:1", "scripts folder"), (repo_wins.profiles["local"]["base-url"], repo_wins.source))
        self.assertEqual(("http://env:1", "env GATA_IN_CONFIG"), (env_wins.profiles["local"]["base-url"], env_wins.source))

    def test_invalid_toml_names_the_file(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d, "gata-in.toml")
            p.write_text("[profiles.local\n", encoding="utf-8")
            with self.assertRaises(ConfigError) as e:
                load_config({"GATA_IN_CONFIG": str(p)})
        self.assertIn("gata-in.toml", str(e.exception))

    def test_default_locations(self):
        self.assertEqual(Path("C:/Users/k/AppData/Roaming/gata/gata-in.toml"),
                         default_config_path({"APPDATA": "C:/Users/k/AppData/Roaming"}, "win32"))
        self.assertEqual(Path("/x/gata/gata-in.toml"), default_config_path({"XDG_CONFIG_HOME": "/x"}, "linux"))


class MaskTest(unittest.TestCase):

    def test_mask(self):
        self.assertEqual("gpk_…yz", mask("gpk_abcdefghijklmnopqrstuvwxyz"))
        self.assertEqual("chan…me", mask("change-me"))
        self.assertEqual("****", mask("abcd"))
        self.assertEqual("", mask(None))


if __name__ == "__main__":
    unittest.main()

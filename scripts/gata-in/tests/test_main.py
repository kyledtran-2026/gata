import contextlib
import io
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from gata_in.main import build_parser, main
from tests.fake_gata import FakeGata

CLEAN_ENV = {k: v for k, v in os.environ.items()
             if k not in ("GATA_BASE_URL", "GATA_API_KEY", "GATA_PROFILE", "GATA_IN_CONFIG")}


# No config file from the machine running the tests: not the checkout's scripts/gata-in.toml, not
# the user's own. A test that wants one sets GATA_IN_CONFIG.
NO_FILES = {"XDG_CONFIG_HOME": "/nonexistent", "APPDATA": "/nonexistent"}


def run(argv, env=None):
    out, err = io.StringIO(), io.StringIO()
    with mock.patch.dict(os.environ, {**CLEAN_ENV, **NO_FILES, **(env or {})}, clear=True), \
            mock.patch("gata_in.config.REPO_CONFIG", Path("/nonexistent/gata-in.toml")), \
            contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        try:
            code = main(argv)
        except SystemExit as e:  # argparse usage errors and --help
            code = e.code
    return code, out.getvalue(), err.getvalue()


class ParserTest(unittest.TestCase):

    def test_global_options_before_or_after_the_action(self):
        before = build_parser().parse_args(["--profile", "gov", "config", "show"])
        after = build_parser().parse_args(["config", "show", "--profile", "gov"])
        self.assertEqual("gov", before.profile)
        self.assertEqual("gov", after.profile)

    def test_unknown_action_is_a_usage_error(self):
        code, _, err = run(["config", "nope"])
        self.assertEqual(2, code)
        self.assertIn("invalid choice", err)

    def test_area_without_action_prints_its_help(self):
        code, out, _ = run(["config"])
        self.assertEqual(2, code)
        self.assertIn("show", out)


class ConfigShowTest(unittest.TestCase):

    def test_shows_sources_and_masks_the_key(self):
        code, out, _ = run(["config", "show"], env={
            "GATA_API_KEY": "gpk_0123456789abcdef", "XDG_CONFIG_HOME": "/nonexistent", "APPDATA": "/nonexistent"})
        self.assertEqual(0, code)
        self.assertIn("gpk_…ef", out)
        self.assertNotIn("0123456789", out)
        self.assertIn("env GATA_API_KEY", out)
        self.assertIn("built-in defaults apply", out)

    def test_bad_profile_exits_2(self):
        code, _, err = run(["config", "show", "--profile", "nope"],
                           env={"XDG_CONFIG_HOME": "/nonexistent", "APPDATA": "/nonexistent"})
        self.assertEqual(2, code)
        self.assertIn("Unknown profile 'nope'", err)

    def test_check_calls_the_server(self):
        with FakeGata() as gata, tempfile.TemporaryDirectory() as d:
            gata.route("GET", "/api/v1/customers", [{"id": "c1"}, {"id": "c2"}])
            cfg = Path(d, "gata-in.toml")
            cfg.write_text(f'[profiles.local]\nbase-url = "{gata.url}"\napi-key = "k-from-file"\n', encoding="utf-8")
            code, out, _ = run(["config", "show", "--check"], env={"GATA_IN_CONFIG": str(cfg)})
        self.assertEqual(0, code)
        self.assertIn("Check OK", out)
        self.assertIn("2 customer(s)", out)
        self.assertEqual("k-from-file", gata.requests[0].headers["X-API-Key"])

    def test_check_reports_an_unreachable_server(self):
        code, out, _ = run(["config", "show", "--check", "--base-url", "http://127.0.0.1:9", "--api-key", "k"])
        self.assertEqual(1, code)
        self.assertIn("Check failed", out)

    def test_check_without_a_key_exits_2(self):
        code, _, err = run(["config", "show", "--check"],
                           env={"XDG_CONFIG_HOME": "/nonexistent", "APPDATA": "/nonexistent"})
        self.assertEqual(2, code)
        self.assertIn("No API key", err)


if __name__ == "__main__":
    unittest.main()

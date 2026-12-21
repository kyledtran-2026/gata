import re
import shutil
import tempfile
import unittest
from pathlib import Path

from gata_in.commands.keys import key_hash, key_id, make_platform_key
from tests.test_main import run as cli


class PlatformKeyTest(unittest.TestCase):

    def test_format(self):
        key = make_platform_key()
        self.assertRegex(key, r"^gpk_[A-Za-z0-9_-]{43}$")  # 32 bytes, base64url, no padding
        self.assertNotEqual(key, make_platform_key())

    def test_hash_matches_printf_sha256sum(self):
        # printf '%s' gpk_test | sha256sum
        self.assertEqual("72aa4bb55bdd2a28ac83ae50b476d0fd7a514c02a7a40356445a2e703f86cbd3", key_hash("gpk_test"))

    def test_command_prints_key_and_hash(self):
        code, out, _ = cli(["keys", "new-api-key"])
        self.assertEqual(0, code)
        key = re.search(r"(gpk_\S+)", out).group(1)
        self.assertIn(f"sha256:{key_hash(key)}", out)


@unittest.skipUnless(shutil.which("openssl"), "openssl not on the PATH")
class ReleaseKeyTest(unittest.TestCase):

    def test_creates_pair_and_refuses_to_overwrite(self):
        with tempfile.TemporaryDirectory() as d:
            code, out, _ = cli(["keys", "new-release-key", "--dir", d, "--name", "rk"])
            self.assertEqual(0, code, out)
            self.assertTrue(Path(d, "rk.key").read_text().startswith("-----BEGIN PRIVATE KEY-----"))
            self.assertRegex(out, r"Key id:\s+[0-9a-f]{16}\n")
            code, _, err = cli(["keys", "new-release-key", "--dir", d, "--name", "rk"])
            self.assertEqual(2, code)
            self.assertIn("already exists", err)

    def test_key_id_of_known_der(self):
        self.assertEqual("e3b0c44298fc1c14", key_id(b""))


if __name__ == "__main__":
    unittest.main()

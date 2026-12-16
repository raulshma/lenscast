"""Exercise the workflow entry point against an isolated history of release tags."""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().with_name("versions.py")


class ReleaseVersionsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / "app").mkdir()
        self.git("init", "-q")
        self.bump("0.2.6", 2063)
        self.publish("0.2.6")
        self.git("tag", "v0.2.7-beta.1")
        self.git("tag", "v0.2.7-beta.2")

    def git(self, *args):
        subprocess.run(["git", *args], cwd=self.root, check=True)

    def bump(self, name, code):
        (self.root / "app/build.gradle.kts").write_text(
            f'    versionCode = {code}\n    versionName = "{name}"\n'
        )

    def publish(self, name):
        self.git("add", "app")
        self.git(
            "-c", "user.name=test", "-c", "user.email=test@example.org",
            "commit", "--no-gpg-sign", "-qm", name,
        )
        self.git("tag", f"v{name}")

    def calculate(self, channel, ref="", error=None):
        result = subprocess.run(
            [sys.executable, SCRIPT, channel, ref], cwd=self.root, capture_output=True, text=True
        )
        if error:
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(error, result.stderr)
            self.assertEqual(result.stdout, "")
            return
        self.assertEqual(result.returncode, 0, result.stderr)
        outputs = dict(line.split("=") for line in result.stdout.splitlines())
        self.assertEqual(outputs["tag"], "v" + outputs["version_name"])
        base = int(outputs["version_base"])
        self.assertEqual(int(outputs["version_code"]), base + 3)
        return outputs["version_name"], (base + 1, base + 2, base + 3)

    def test_existing_betas_through_next_cycle(self):
        self.assertEqual(self.calculate("beta"), ("0.2.7-beta.3", (2070, 2071, 2072)))
        self.git("tag", "v0.2.7-beta.3")
        self.assertEqual(self.calculate("beta"), ("0.2.7-beta.4", (2073, 2074, 2075)))
        self.git("tag", "v0.2.7-beta.9")
        self.git("tag", "v0.2.7-beta.31")
        self.assertEqual(self.calculate("beta"), ("0.2.7-beta.32", (2157, 2158, 2159)))
        self.git("tag", "v0.2.7-beta.32")
        self.calculate("beta", error="At most 32")
        self.bump("0.2.7", 2163)
        self.assertEqual(self.calculate("stable", "v0.2.7"), ("0.2.7", (2161, 2162, 2163)))
        self.publish("0.2.7")
        self.assertEqual(self.calculate("beta"), ("0.2.8-beta.1", (2164, 2165, 2166)))

    def test_dispatch(self):
        self.assertEqual(
            self.calculate("beta", "v0.2.7-beta.10"), ("0.2.7-beta.10", (2091, 2092, 2093))
        )
        self.calculate("beta", "0.2.7-beta.2", error="advance past")
        self.calculate("beta", "0.2.7-beta.33", error="At most 32")
        self.calculate("beta", "0.2.7-beta.0", error="Expected a beta")

    def test_fdroid_literals(self):
        self.bump("0.2.7", 2073)
        self.calculate("stable", "v0.2.7", error="0.2.7 (2163)")
        self.calculate("beta", error="0.2.6 (2063)")
        self.bump("0.2.6", 2163)
        self.calculate("stable", "v0.2.7", error="0.2.7 (2163)")

    def test_new_minor_uses_same_spacing(self):
        self.bump("0.3.0", 2163)
        self.assertEqual(
            self.calculate("stable", "release/v0.3.0"), ("0.3.0", (2161, 2162, 2163))
        )

    def test_numeric_stable_order_and_stale_checkout(self):
        self.bump("0.2.9", 2363)
        self.publish("0.2.9")
        self.bump("0.2.10", 2463)
        self.publish("0.2.10")
        self.assertEqual(self.calculate("beta"), ("0.2.11-beta.1", (2464, 2465, 2466)))
        self.bump("0.2.9", 2363)
        self.calculate("beta", error="0.2.10 (2463)")

#!/usr/bin/env python3
"""Exercise the actual CI SDK step with inert tools; never downloads an SDK."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import textwrap
import unittest

ROOT = Path(__file__).resolve().parents[3]
FILES = [ROOT / "codemagic.yaml", ROOT / "apps/dimodori-android/codemagic.yaml"]


def sdk_step(path):
    match = re.search(
        r"(?m)^      - name: Prepare Android SDK\n"
        r"        script: \|\n((?:          .*\n|\n)+)",
        path.read_text(),
    )
    if not match:
        raise AssertionError(f"SDK preparation step missing in {path.name}")
    return textwrap.dedent(match.group(1))


class CodemagicSdkChecks(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix="dimodori-sdk-check-")
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.sdk = self.root / "android sdk"
        self.sdk.mkdir()
        self.bin = self.root / "mock-bin"
        self.bin.mkdir()
        self.env_file = self.root / "build.env"
        # No credentials or signing environment are passed to the child process.
        self.env = {
            "PATH": os.environ["PATH"],
            "HOME": str(self.root),
            "ANDROID_HOME": str(self.sdk),
            "CM_ENV": str(self.env_file),
            "MOCK_ARGUMENTS": str(self.root / "arguments.txt"),
        }

    def manager(self, location=None):
        location = location or self.bin / "sdkmanager"
        location.parent.mkdir(parents=True, exist_ok=True)
        location.write_text(textwrap.dedent("""\
            #!/usr/bin/env bash
            set -euo pipefail
            printf '%s\\n' "$@" > "$MOCK_ARGUMENTS"
            if [[ "${MOCK_FAIL:-0}" != 0 ]]; then exit "$MOCK_FAIL"; fi
            if [[ "${MOCK_INCOMPLETE:-0}" == 1 ]]; then exit 0; fi
            root="${1#--sdk_root=}"
            mkdir -p "$root/platforms/android-37" "$root/build-tools/36.0.0"
            touch "$root/platforms/android-37/android.jar" "$root/build-tools/36.0.0/aapt2"
            chmod +x "$root/build-tools/36.0.0/aapt2"
        """))
        location.chmod(0o755)
        if location.parent == self.bin:
            self.env["PATH"] = str(self.bin) + os.pathsep + self.env["PATH"]

    def run_step(self):
        return subprocess.run(["bash"], input=sdk_step(FILES[0]), env=self.env,
                              text=True, capture_output=True, timeout=10)

    def test_both_workflows_share_the_same_step_before_private_files(self):
        self.assertEqual(sdk_step(FILES[0]), sdk_step(FILES[1]))
        for path in FILES:
            text = path.read_text()
            self.assertLess(text.index("name: Prepare Android SDK"),
                            text.index("name: Restore private build files"))
            checked = subprocess.run(["bash", "-n"], input=sdk_step(path),
                                     text=True, capture_output=True)
            self.assertEqual(0, checked.returncode, checked.stderr)
        self.assertNotIn("--licenses", sdk_step(FILES[0]))
        self.assertNotIn("yes |", sdk_step(FILES[0]))

    def test_installation_uses_exact_packages_and_exports_both_sdk_paths(self):
        self.manager()
        result = self.run_step()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            [f"--sdk_root={self.sdk}", "--install", "platforms;android-37", "build-tools;36.0.0"],
            (self.root / "arguments.txt").read_text().splitlines(),
        )
        self.assertEqual(f"ANDROID_HOME={self.sdk}\nANDROID_SDK_ROOT={self.sdk}\n",
                         self.env_file.read_text())

    def test_sdk_root_is_supported_when_android_home_is_missing(self):
        self.manager()
        self.env.pop("ANDROID_HOME")
        self.env["ANDROID_SDK_ROOT"] = str(self.sdk)
        self.assertEqual(0, self.run_step().returncode)
        self.assertIn(f"ANDROID_HOME={self.sdk}", self.env_file.read_text())

    def test_command_line_tools_location_is_supported(self):
        self.manager(self.sdk / "cmdline-tools/latest/bin/sdkmanager")
        self.assertEqual(0, self.run_step().returncode)
        self.assertTrue(self.env_file.exists())

    def test_missing_sdk_path_fails_before_installing_anything(self):
        self.manager()
        self.env.pop("ANDROID_HOME")
        self.assertNotEqual(0, self.run_step().returncode)
        self.assertFalse((self.root / "arguments.txt").exists())
        self.assertFalse(self.env_file.exists())

    def test_installation_error_is_not_hidden(self):
        self.manager()
        self.env["MOCK_FAIL"] = "9"
        self.assertEqual(9, self.run_step().returncode)
        self.assertFalse(self.env_file.exists())

    def test_success_without_actual_components_still_fails(self):
        self.manager()
        self.env["MOCK_INCOMPLETE"] = "1"
        result = self.run_step()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("SDK installation is incomplete", result.stderr)
        self.assertFalse(self.env_file.exists())


if __name__ == "__main__":
    unittest.main()

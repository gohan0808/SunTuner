"""Check the assembled release before signing. Set ANDROID_HOME to the SDK."""
import os
from pathlib import Path
import re
import subprocess
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[4]
APK = ROOT / "app/build/outputs/apk/release/app-release-unsigned.apk"
PREBUILT = ROOT / "kernel/prebuilt"


class ReleaseTests(unittest.TestCase):
    def test_only_current_kernel_modules_are_packaged(self):
        expected = {
            "assets/backend/modules/" + path.relative_to(PREBUILT).as_posix(): path
            for path in PREBUILT.rglob("*.ko")
        }
        self.assertTrue(expected)
        with ZipFile(APK) as apk:
            self.assertCountEqual([n for n in apk.namelist() if n.endswith(".ko")], expected.keys())
            for name, source in expected.items():
                self.assertTrue(apk.read(name) == source.read_bytes(), name)

    def test_no_smem_reader_or_loader_in_release(self):
        with ZipFile(APK) as apk:
            for name in apk.namelist():
                if not name.startswith("assets/backend/") or name.endswith("/"):
                    continue
                self.assertNotIn("smem473", name.lower())
                payload = apk.read(name)
                self.assertFalse(b"smem473" in payload.lower(), name)
                self.assertFalse(b"qcom_smem_get" in payload, name)

    def test_packaged_backend(self):
        with ZipFile(APK) as apk:
            for name in ("controller.sh", "crash_logs.sh"):
                source = ROOT / "app/src/main/assets/backend" / name
                self.assertTrue(apk.read("assets/backend/" + name) == source.read_bytes(), name)
            for name in ("cdt_tool", "cpr_rails_tool", "load", "crash_log_filter"):
                self.assertEqual(apk.read("assets/backend/" + name)[:4], b"\x7fELF", name)

    def test_release_identity_and_notes(self):
        sdk_path = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        if not sdk_path:
            properties = (ROOT / "local.properties").read_text(encoding="utf-8")
            sdk_path = next(line[8:] for line in properties.splitlines() if line.startswith("sdk.dir="))
        sdk = Path(sdk_path)
        output = subprocess.check_output(
            [sdk / "build-tools/36.0.0/aapt2", "dump", "badging", APK], text=True,
        )
        fields = dict(re.findall(r"(\w+)='([^']*)'", output.splitlines()[0]))
        notes = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8").split("\n## ")[1:]
        latest = next(entry.splitlines()[0] for entry in notes if not entry.startswith("Unreleased\n"))
        version = os.environ.get("RELEASE_VERSION", latest)
        self.assertEqual(fields["name"], "io.washy.sm8750.tuner")
        self.assertEqual(fields["versionName"], version)
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        default_code = re.search(r'releaseVersionCode"\)\.orElse\("(\d+)"', gradle).group(1)
        self.assertEqual(fields["versionCode"], os.environ.get("RELEASE_VERSION_CODE", default_code))
        if os.environ.get("GENERATE_RELEASE_NOTES") == "true":
            return
        matching = [entry.partition("\n")[2].strip() for entry in notes if entry.splitlines()[0] == version]
        self.assertEqual(len(matching), 1)
        self.assertTrue(matching[0])


if __name__ == "__main__":
    unittest.main(verbosity=2)

"""Host-side tests for crash_log_filter.c. Run with python3 app/src/test/native/test_crash_log_filter.py."""

import fcntl
import os
from pathlib import Path
import shlex
import stat
import subprocess
import tempfile
import unittest


TEST_DIR = Path(__file__).resolve().parent
SOURCE = TEST_DIR.parents[1] / "main" / "cpp" / "crash_log_filter.c"

BLOCK_A = (
    "<kernel-panic-begin>\n"
    "log-time: 2026-12-15 10:00:00\n"
    "kernel_panic COMM=kworker|FST_FRAME=foo\n"
    "<kernel-panic-end>\n"
)
BLOCK_B = (
    "<kernel-panic-begin>\n"
    "log-time:  2026-12-15 11:22:33\n"
    "kernel_panic COMM=binder|FST_FRAME=bar\n"
    "payload <kernel-panic-end>extra\n"
    "<kernel-panic-end>"  # intentionally no trailing newline
)


class CrashLogFilterTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls._build_dir = tempfile.TemporaryDirectory(prefix="suntuner-filter-build-")
        cls.addClassCleanup(cls._build_dir.cleanup)
        cls.tool = Path(cls._build_dir.name) / "crash_log_filter"
        subprocess.run(
            [
                *shlex.split(os.environ.get("CC", "cc")),
                "-std=c17", "-O2", "-Wall", "-Wextra", "-Werror",
                str(SOURCE), "-o", str(cls.tool),
            ],
            check=True,
        )

    def setUp(self):
        self._dir = tempfile.TemporaryDirectory(prefix="suntuner-filter-test-")
        self.addCleanup(self._dir.cleanup)
        self.root = Path(self._dir.name)

    def test_removes_final_block_without_trailing_newline_and_flexible_spacing(self):
        log = self.root / "critical.log"
        log.write_text("header\n" + BLOCK_A + BLOCK_B, encoding="utf-8")
        with log.open("rb") as f:
            res = subprocess.run(
                [str(self.tool), "2026-12-15 11:22:33", "kernel_panic COMM=binder|FST_FRAME=bar"],
                stdin=f, capture_output=True, text=True,
            )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertEqual(res.stdout, "header\n" + BLOCK_A)

    def test_ignores_delimiter_prefix_inside_payload(self):
        log = self.root / "critical.log"
        log.write_text(BLOCK_B, encoding="utf-8")
        with log.open("rb") as f:
            res = subprocess.run([str(self.tool)], stdin=f, capture_output=True, text=True)
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertEqual(res.stdout, "")

    def test_only_matches_first_log_time_and_first_marker(self):
        sample = (
            "<kernel-panic-begin>\n"
            "log-time: 2026-12-15 01:02:03\n"
            "log-time: 2026-12-15 09:09:09\n"
            "kernel_panic first\n"
            "kernel_panic second\n"
            "<kernel-panic-end>\n"
        )
        log = self.root / "critical.log"
        log.write_text(sample, encoding="utf-8")
        with log.open("rb") as f:
            miss = subprocess.run(
                [str(self.tool), "2026-12-15 09:09:09", "kernel_panic first"],
                stdin=f, capture_output=True, text=True,
            )
        self.assertEqual(miss.returncode, 3)
        with log.open("rb") as f:
            miss2 = subprocess.run(
                [str(self.tool), "2026-12-15 01:02:03", "kernel_panic second"],
                stdin=f, capture_output=True, text=True,
            )
        self.assertEqual(miss2.returncode, 3)
        with log.open("rb") as f:
            hit = subprocess.run(
                [str(self.tool), "2026-12-15 01:02:03", "kernel_panic first"],
                stdin=f, capture_output=True, text=True,
            )
        self.assertEqual(hit.returncode, 0)
        self.assertEqual(hit.stdout, "")

    def test_replace_mode_is_atomic_and_preserves_mode(self):
        log = self.root / "critical.log"
        log.write_text("prefix\n" + BLOCK_A + BLOCK_B, encoding="utf-8")
        log.chmod(0o640)
        res = subprocess.run(
            [str(self.tool), "--replace", str(log), "2026-12-15 10:00:00", "kernel_panic COMM=kworker|FST_FRAME=foo"],
            capture_output=True, text=True,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertEqual(log.read_text(encoding="utf-8"), "prefix\n" + BLOCK_B)
        self.assertEqual(stat.S_IMODE(log.stat().st_mode), 0o640)
        leftovers = [p for p in self.root.iterdir() if p.name.startswith(".suntuner-crash.")]
        self.assertEqual(leftovers, [])

    def test_replace_mode_refuses_symlink_target(self):
        secret = self.root / "secret.txt"
        secret.write_text(BLOCK_A, encoding="utf-8")
        link = self.root / "critical.log"
        link.symlink_to(secret)
        res = subprocess.run([str(self.tool), "--replace", str(link)], capture_output=True, text=True)
        self.assertNotEqual(res.returncode, 0)
        self.assertEqual(secret.read_text(encoding="utf-8"), BLOCK_A)

    def test_replace_mode_reports_busy_when_flock_held(self):
        log = self.root / "critical.log"
        log.write_text(BLOCK_A, encoding="utf-8")
        with log.open("r+b") as held:
            fcntl.flock(held.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            res = subprocess.run([str(self.tool), "--replace", str(log)], capture_output=True, text=True)
        self.assertEqual(res.returncode, 4)
        self.assertEqual(log.read_text(encoding="utf-8"), BLOCK_A)


if __name__ == "__main__":
    unittest.main(verbosity=2)

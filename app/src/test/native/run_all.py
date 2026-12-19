"""Run all host-side native C & shell verification suites for SunTuner."""

from pathlib import Path
import subprocess
import sys

TEST_DIR = Path(__file__).resolve().parent
APP_ROOT = TEST_DIR.parents[2]
BACKEND_DIR = APP_ROOT / "src" / "main" / "assets" / "backend"


def run(cmd):
    print(f"==> {' '.join(str(c) for c in cmd)}", flush=True)
    subprocess.run(cmd, check=True)


def main():
    for sh_script in sorted(BACKEND_DIR.glob("*.sh")):
        run(["sh", "-n", sh_script])
    for suite in [
        TEST_DIR / "test_cdt_key7.py",
        TEST_DIR / "test_controller.py",
        TEST_DIR / "test_crash_log_filter.py",
        TEST_DIR / "test_cpr_rails_tool.py",
    ]:
        run([sys.executable, suite])
    print("ALL NATIVE & SHELL SUITES PASSED")


if __name__ == "__main__":
    main()

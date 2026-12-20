"""Run controller dispatch on a temporary filesystem with fake Android commands."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[2] / "main/assets/backend/controller.sh"
BOOT = "11111111-2222-3333-4444-555555555555"


class ControllerTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.session = self.root / "session"
        self.session.mkdir()
        (self.session / "boot").write_text(BOOT)
        (self.root / "boot-id").write_text(BOOT)
        (self.root / "persistent").mkdir()
        self.journal = self.root / "persistent/cdt-orig.bin.transaction"
        self.marker = self.session / "cdt-enable.boot"
        self.policy = self.root / "cpu/cpufreq/policy0"
        self.policy.mkdir(parents=True)
        (self.root / "cpu/online").write_text("0-2\n")
        (self.policy / "related_cpus").write_text("0 1 2\n")
        (self.policy / "scaling_available_frequencies").write_text("1000000\n")
        for folder in ("sm8750", "sm8850/android16-5-4k", "sm8850/android16-6-4k", "sm89xx/android17-5-4k"):
            directory = self.root / "modules" / folder
            directory.mkdir(parents=True)
            for module in ("qcom-scmi-ro", "stress-qos"):
                (directory / (module + ".ko")).touch()
        (self.root / "cdt_tool").write_text("""#!/bin/sh
case "$1" in
    recover) rm -f "$3.transaction"; echo "CDT_RECOVERY=$RECOVERY" ;;
    status) [ "$DISK" != unreadable ] || exit 1; echo "CDT_DISK=$DISK"; echo "XBL_CDT=${XBL:-unknown}"; echo "CDT_LAYOUT_CAN_ENABLE=${LAYOUT:-0}" ;;
    build) echo image > "$4" ;;
    enable) echo "CDT_ACTION=enabled_verified"; echo "CDT_RESULT=verified" ;;
    *) exit 99 ;;
esac
""")
        src = SOURCE.read_text().replace("PATH=/system/bin", "PATH=/usr/bin:/bin")
        src = src.replace("root=/data/adb/sm8750-tuner", "root=$bundle")
        src = src.replace("cpu=/sys/devices/system/cpu", "cpu=$root/cpu")
        src = src.replace("/sys/bus/scmi_protocol", "$root/scmi")
        src = src.replace("modules=/sys/module", "modules=$root/sys")
        src = src.replace("boot_file=/proc/sys/kernel/random/boot_id", "boot_file=$root/boot-id")
        self.assertNotIn("/data/adb/", src)
        self.assertNotIn("cpu=/sys/", src)
        self.assertNotIn("modules=/sys/", src)
        hook = 'if [ "$action" = crash_logs ]; then'
        self.assertIn(hook, src)
        stubs = """
id() { echo 0; }
getprop() { echo "$SOC"; }
uname() { echo "$RELEASE"; }
getconf() { echo "$PAGES"; }
find_partition_dev() { echo "$root/$1"; }
collect_diagnostics() { echo "DIAGNOSTIC_BOOT_ID=$(cat "$boot_file")"; }
probe_scmi_perf() { exit 99; }
insmod() {
    echo "$@" >> "$root/insertions"
    case "${INSERT:-}" in
        reject) return 1 ;;
        scmi) mkdir -p "$modules/qcom_scmi_ro" ;;
        accept|mismatch)
            params="$modules/sm8750_stress_qos/parameters"
            mkdir -p "$params"
            if [ "${2%%=*}" = targets ]; then
                echo "${2#*=}" > "$params/targets"
                if [ "$INSERT" = mismatch ]; then echo "0-2:1000000" > "$params/targets"; fi
                return 0
            fi
            echo "${2#*=}" > "$params/pdp0_khz"
            echo "${3#*=}" > "$params/pdp1_khz"
            if [ "$INSERT" = mismatch ]; then echo 0 > "$params/pdp0_khz"; fi ;;
        *) exit 99 ;;
    esac
}
rmmod() {
    [ "$REMOVE" = yes ] || return 1
    if [ -d "$modules/$1/parameters" ]; then
        rm -f "$modules/$1/parameters/"*
        rmdir "$modules/$1/parameters"
    fi
    rmdir "$modules/$1"
}
if [ "$action" = test_module ]; then kernel_module_asset "$1"; exit; fi
"""
        self.script = self.root / "controller.sh"
        self.script.write_text(src.replace(hook, stubs + hook))

    def invoke(self, *args, **opts):
        env = dict(os.environ, SOC="SM8950", RELEASE="6.18.21-android17-5-test", PAGES="4096", REMOVE="no")
        env.update(opts)
        return subprocess.run(["sh", self.script, self.root, *args], env=env,
                              text=True, capture_output=True, timeout=5)

    def test_smem_snapshot_gates_and_cleanup(self):
        hook = 'if [ "$action" = cpr_rails ]; then'
        stub = """
if [ "$action" = test_smem ]; then
    work=$root/session
    insmod() {
        echo "$asset" >> "$root/loads"
        [ "$INSERT" != fail ] || return 1
        mkdir -p "$params"
        echo "${2#*=}" > "$params/owner"
        echo "$SIZE" > "$params/item_size"
        if [ "$INSERT" = short ]; then
            printf '%02048d' 0 > "$params/part0"
            printf '%012d' 0 > "$params/part1"
            return 0
        fi
        [ "$INSERT" = complete ] || return 0
        for n in $(seq 0 15); do printf '%02048d' 0 > "$params/part$n"; done
    }
    read_smem473
    exit
fi
"""
        self.script.write_text(self.script.read_text().replace(hook, stub + hook))
        mod = self.root / "sys/sm8750_smem473_ro"
        release = "6.6.118-android15-8-other-vendor"

        def read(insert="complete", remove="yes", kernel=release, soc="SM8750", pages="4096", size="16384"):
            return self.invoke("test_smem", SOC=soc, INSERT=insert, REMOVE=remove,
                               RELEASE=kernel, PAGES=pages, SIZE=size)

        self.assertEqual(read().stdout, "")  # Missing asset
        for folder in ("sm8750", "sm8850/android16-5-4k", "sm8850/android16-6-4k", "sm89xx/android17-5-4k"):
            (self.root / "modules" / folder / "smem473-ro.ko").touch()
        self.assertEqual(read(kernel="6.6.1-android16-8").stdout, "")
        self.assertEqual(read(soc="SM9999").stdout, "")
        self.assertEqual(read(pages="16384").stdout, "")
        mod.mkdir(parents=True)
        self.assertEqual(read().stdout, "")
        self.assertTrue(mod.exists())
        mod.rmdir()
        self.assertFalse((self.root / "loads").exists())
        for soc, kernel, folder in [
            ("SM8750", release, "sm8750"),
            ("sm8750p", "6.6.162-android15-9", "sm8750"),
            ("SM8845", "6.6.139-android15-8-custom", "sm8750"),
            ("SM8850", "6.12.23-android16-5-test", "sm8850/android16-5-4k"),
            ("SM8850P", "6.12.69-android16-6-test", "sm8850/android16-6-4k"),
            ("SM8750", "6.12.80-android16-7-test", "sm8850/android16-6-4k"),
            *[(soc, "6.18.21-android17-5-test", "sm89xx/android17-5-4k")
              for soc in ("SM8950", "SM8950P", "SM8975", "SM8975P")],
        ]:
            with self.subTest(soc=soc, kernel=kernel):
                result = read("short", kernel=kernel, soc=soc, size="1030")
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout, f"SMEM473 {BOOT} " + "0" * 2060 + "\n")
                asset = self.root / "modules" / folder / "smem473-ro.ko"
                self.assertEqual((self.root / "loads").read_text().splitlines()[-1], str(asset))
                self.assertFalse(mod.exists())
        for size in ("5", "16385", "garbage"):
            self.assertEqual(read(size=size).stdout, "")
            self.assertFalse(mod.exists())
        for insert in ("fail", "partial", "complete"):
            result = read(insert)
            self.assertEqual(result.returncode, 0, result.stderr)
            expected = f"SMEM473 {BOOT} " + "0" * 32768 + "\n" if insert == "complete" else ""
            self.assertEqual(result.stdout, expected)
            self.assertFalse(mod.exists())
        result = read(remove="no")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")

    def test_module_allowlist(self):
        for soc, release, expected in [
            ("", "6.6.1-android15-8-test", None),
            ("SM9999", "6.6.1-android15-8-test", None),
            ("SM8750", "6.6.1-android15-8-test", "sm8750"),
            ("SM8850", "6.12.23-android16-5-test", "sm8850/android16-5-4k"),
            ("SM8850P", "6.12.69-android16-6-test", "sm8850/android16-6-4k"),
            ("SM8850", "6.18.21-android17-5-test", None),
            ("SM8850", "6.12.69-android16-7-test", "sm8850/android16-6-4k"),
            ("SM8850P", "6.12.95-android16-12-vendor", "sm8850/android16-6-4k"),
            ("SM8850", "6.12.23-android16-4-test", "sm8850/android16-5-4k"),
            ("SM8850", "6.12.23-android17-7-test", None),
            ("SM8850", "6.18.23-android16-7-test", None),
            ("SM8850", "6.12.23-android16-7x-test", None),
            ("SM8850", "6.12.23-android16--test", None),
            ("SM8850", "6.12.23-android16-unknown-test", None),
            ("SM8950", "6.18.21-android17-7-test", "sm89xx/android17-5-4k"),
            ("SM8975", "6.18.32-android17-4-test", "sm89xx/android17-5-4k"),
            ("SM8975P", "6.18.32-android17-12-vendor", "sm89xx/android17-5-4k"),
            ("SM8950", "6.18.21-android16-7-test", None),
            ("SM8975", "6.12.21-android17-7-test", None),
            ("SM8975P", "6.18.21-android17-7x-test", None),
            ("SM8950P", "6.18.21-android17--test", None),
            ("SM8950", "6.18.x-android17-7-test", None),
            ("SM8950P", "6.18.21-android17-5-test", "sm89xx/android17-5-4k"),
        ]:
            for module in ("qcom-scmi-ro", "stress-qos"):
                with self.subTest(soc=soc, release=release, module=module):
                    res = self.invoke("test_module", module, SOC=soc, RELEASE=release)
                    if expected:
                        self.assertEqual(res.returncode, 0, res.stderr)
                        self.assertEqual(res.stdout.strip(), f"modules/{expected}/{module}.ko")
                    else:
                        self.assertNotEqual(res.returncode, 0)
                        self.assertEqual(res.stdout, "")
        res = self.invoke("test_module", "stress-qos", SOC="SM8850", RELEASE="6.12.69-android16-6-test", PAGES="16384")
        self.assertNotEqual(res.returncode, 0)

    def test_sm8850_fallback_reports_candidates_without_loading(self):
        (self.policy / "related_cpus").write_text("0 1 2 3 4 5\n")
        for generation, pages, state in [(5, 4096, "1"), (6, 4096, "1"), (7, 4096, "candidate"),
                                         (4, 4096, "candidate"), (7, 16384, "0")]:
            with self.subTest(generation=generation, pages=pages):
                res = self.invoke("read_frequencies", SOC="SM8850P", PAGES=str(pages),
                                  RELEASE=f"6.12.69-android16-{generation}-vendor")
                self.assertEqual(res.returncode, 0, res.stderr)
                self.assertIn(f"FIXED {state}", res.stdout.splitlines())
                self.assertIn(f"VOLTAGE {state}", res.stdout.splitlines())
        self.assertFalse((self.root / "insertions").exists())
        (self.root / "modules/sm8850/android16-6-4k/qcom-scmi-ro.ko").unlink()
        res = self.invoke("read_frequencies", SOC="SM8850", RELEASE="6.12.69-android16-7-test")
        self.assertIn("FIXED candidate", res.stdout)
        self.assertIn("VOLTAGE 0", res.stdout)

    def test_sm8850_candidate_requires_valid_scmi_data(self):
        (self.policy / "related_cpus").write_text("0 1 2 3 4 5\n")
        snapshot = self.root / "scmi/drivers/qcom-scmi-ro/perf/snapshot"
        snapshot.parent.mkdir(parents=True)
        opts = dict(SOC="SM8850", RELEASE="6.12.95-android16-7-test", REMOVE="yes", DISK="stock")
        # Both domains supply 800 mV at 1 GHz, with coefficients 100 and 150.
        valid = "0,0,0,64000,0,1000000,0\n1,0,0,96000,0,1000000,0\n"
        for insert, data, expected in [
            ("reject", valid, False),
            ("scmi", valid.replace("64000", "64001"), False),
            ("scmi", valid.splitlines()[0], False),
            ("scmi", valid, True),
        ]:
            with self.subTest(insert=insert, data=data):
                snapshot.write_text(data)
                res = self.invoke("read", INSERT=insert, **opts)
                self.assertEqual(res.returncode, 0 if expected else 42, res.stderr)
                self.assertEqual("BEGIN current" in res.stdout, expected)
                self.assertFalse((self.root / "sys/qcom_scmi_ro").exists())
                freq = self.invoke("read_frequencies", **opts)
                self.assertEqual(freq.returncode, 0, freq.stderr)
                self.assertIn("POLICY 0 1000000", freq.stdout)

    def test_sm8850_qos_trial_checks_parameters_and_cleans_up(self):
        (self.policy / "related_cpus").write_text("0 1 2 3 4 5\n")
        (self.policy / "scaling_available_governors").write_text("performance schedutil\n")
        governor = self.policy / "scaling_governor"
        governor.write_text("schedutil\n")
        (self.root / "load").write_text("#!/bin/sh\necho WORKER_STARTED\n")
        for insert in ("reject", "mismatch", "accept"):
            with self.subTest(insert=insert):
                res = self.invoke("load", BOOT, "1", "1", "5", "fixed", "targets=0:1000000", "fp",
                                  SOC="SM8850", RELEASE="6.12.69-android16-7-test", INSERT=insert, REMOVE="yes")
                self.assertEqual(res.returncode == 0, insert == "accept", res.stderr)
                self.assertEqual("WORKER_STARTED" in res.stdout, insert == "accept")
                self.assertEqual("QOS_CANDIDATE_FAILED" in res.stderr, insert != "accept")
                self.assertFalse((self.session / "stress-qos").exists())
                self.assertFalse((self.root / "sys/sm8750_stress_qos").exists())
                self.assertEqual(governor.read_text().strip(), "schedutil")

    def setup_tri_policies(self):
        (self.root / "cpu/online").write_text("0-7\n")
        for policy, cores, freq in [(0, "0 1 2", 1000000), (3, "3 4 5", 2000000), (6, "6 7", 3000000)]:
            folder = self.policy.parent / f"policy{policy}"
            folder.mkdir(exist_ok=True)
            (folder / "related_cpus").write_text(cores + "\n")
            (folder / "scaling_available_frequencies").write_text(f"{freq}\n")
            (folder / "scaling_available_governors").write_text("performance schedutil\n")
            (folder / "scaling_governor").write_text("schedutil\n")

    def test_legacy_vendor_kernel_names_keep_exact_modules(self):
        self.setup_tri_policies()
        for soc in ("SM8950", "SM8950P", "SM8975", "SM8975P"):
            for patch in ("21-custom", "21+", "x"):
                opts = dict(SOC=soc, RELEASE=f"6.18.{patch}-android17-5-vendor")
                with self.subTest(**opts):
                    res = self.invoke("read_frequencies", **opts)
                    self.assertEqual(res.returncode, 0, res.stderr)
                    self.assertIn("FIXED 1", res.stdout.splitlines())
                    self.assertIn("VOLTAGE 1", res.stdout.splitlines())
                    status = self.invoke("cdt_status", DISK="stock", **opts)
                    self.assertEqual(status.returncode, 0, status.stderr)
                    self.assertNotIn("CDT_STANDALONE=1", status.stdout)
        for gen in (5, 6):
            res = self.invoke("test_module", "stress-qos", SOC="SM8850P",
                              RELEASE=f"6.12.21-custom-android16-{gen}-vendor")
            self.assertEqual(res.stdout.strip(), f"modules/sm8850/android16-{gen}-4k/stress-qos.ko")

    def test_suffixless_generation_five_keeps_standalone_cdt(self):
        self.setup_tri_policies()
        opts = dict(RELEASE="6.18.21-android17-5", DISK="stock")
        for soc in ("SM8950", "SM8950P", "SM8975", "SM8975P"):
            res = self.invoke("read_frequencies", SOC=soc, **opts)
            self.assertIn("FIXED candidate", res.stdout.splitlines())
            self.assertIn("VOLTAGE candidate", res.stdout.splitlines())
            self.assertIn("CDT_STANDALONE=1", self.invoke("cdt_status", SOC=soc, **opts).stdout)
        for action in ("cdt_export_enabled", "cdt_enable"):
            denied = self.invoke(action, BOOT, LAYOUT="0", **opts)
            self.assertNotEqual(denied.returncode, 0)
            allowed = self.invoke(action, BOOT, LAYOUT="1", **opts)
            self.assertEqual(allowed.returncode, 0, allowed.stderr)
            self.assertIn("CDT_IMAGE_END" if action == "cdt_export_enabled" else "CDT_RESULT=verified", allowed.stdout)
        self.assertFalse((self.root / "insertions").exists())

    def test_only_candidate_read_errors_are_optional(self):
        self.setup_tri_policies()
        (self.root / "scmi").mkdir()
        opts = dict(RELEASE="6.18.21-android17-7-test")
        self.assertEqual(self.invoke("read", INSERT="reject", DISK="stock").returncode, 1)
        self.assertEqual(self.invoke("read", INSERT="reject", DISK="stock", **opts).returncode, 42)
        self.assertEqual(self.invoke("read", INSERT="scmi", REMOVE="yes", DISK="unreadable", **opts).returncode, 1)
        self.assertEqual(self.invoke("read", INSERT="scmi", REMOVE="yes", DISK="stock", **opts).returncode, 42)
        self.assertEqual(self.invoke("read", INSERT="scmi", REMOVE="no", DISK="stock", **opts).returncode, 1)

    def test_sm89xx_generation_candidates_keep_standalone_cdt(self):
        self.setup_tri_policies()
        for soc in ("SM8950", "SM8950P", "SM8975", "SM8975P"):
            for generation, pages, expected in [(5, 4096, "1"), (4, 4096, "candidate"),
                                                (12, 4096, "candidate"), (6, 16384, "0")]:
                with self.subTest(soc=soc, generation=generation, pages=pages):
                    opts = dict(SOC=soc, RELEASE=f"6.18.32-android17-{generation}-vendor", PAGES=str(pages))
                    res = self.invoke("read_frequencies", **opts)
                    self.assertEqual(res.returncode, 0, res.stderr)
                    self.assertIn(f"FIXED {expected}", res.stdout.splitlines())
                    self.assertIn(f"VOLTAGE {expected}", res.stdout.splitlines())
                    status = self.invoke("cdt_status", DISK="stock", **opts)
                    self.assertEqual(status.returncode, 0, status.stderr)
                    self.assertEqual("CDT_STANDALONE=1" in status.stdout, expected != "1")
        self.assertFalse((self.root / "insertions").exists())
        (self.root / "modules/sm89xx/android17-5-4k/qcom-scmi-ro.ko").unlink()
        res = self.invoke("read_frequencies", RELEASE="6.18.32-android17-7-test")
        self.assertIn("FIXED candidate", res.stdout)
        self.assertIn("VOLTAGE 0", res.stdout)

    def test_sm89xx_trial_validates_all_three_scmi_domains(self):
        self.setup_tri_policies()
        snapshot = self.root / "scmi/drivers/qcom-scmi-ro/perf/snapshot"
        snapshot.parent.mkdir(parents=True)
        valid = "0,0,0,288000,0,3000000,0\n1,0,0,48000,0,1000000,0\n2,0,0,128000,0,2000000,0\n"
        for soc in ("SM8950", "SM8975P"):
            opts = dict(SOC=soc, RELEASE="6.18.32-android17-7-test", REMOVE="yes", DISK="stock")
            for insert, data, expected in [
                ("reject", valid, False), ("scmi", valid.replace("128000", "128001"), False),
                ("scmi", valid.split("2,0,0,")[0], False), ("scmi", valid, True),
            ]:
                with self.subTest(soc=soc, insert=insert, data=data):
                    snapshot.write_text(data)
                    res = self.invoke("read", INSERT=insert, **opts)
                    self.assertEqual(res.returncode, 0 if expected else 42, res.stderr)
                    self.assertEqual("BEGIN current" in res.stdout, expected)
                    self.assertFalse((self.root / "sys/qcom_scmi_ro").exists())
                    self.assertIn("POLICY 3 2000000", self.invoke("read_frequencies", **opts).stdout)

    def test_sm89xx_standalone_enable_never_loads_trial_and_marks_pending_plan(self):
        self.setup_tri_policies()
        opts = dict(SOC="SM8975", RELEASE="6.18.32-android17-6-test")
        denied = self.invoke("cdt_enable", BOOT, DISK="stock", LAYOUT="0", **opts)
        self.assertNotEqual(denied.returncode, 0)
        self.assertNotIn("CDT_OPERATION_BEGIN", denied.stdout)
        enabled = self.invoke("cdt_enable", BOOT, DISK="stock", LAYOUT="1", **opts)
        self.assertEqual(enabled.returncode, 0, enabled.stderr)
        self.assertIn("CDT_RESULT=verified", enabled.stdout)
        self.assertFalse((self.root / "insertions").exists())
        self.assertEqual(self.marker.read_text().strip(), BOOT)
        snapshot = self.root / "scmi/drivers/qcom-scmi-ro/perf/snapshot"
        snapshot.parent.mkdir(parents=True)
        snapshot.write_text("0,0,0,288000,0,3000000,0\n1,0,0,48000,0,1000000,0\n2,0,0,128000,0,2000000,0\n")
        (self.root / "persistent/stock-baseline.csv").write_text("# boot_id=prior\n" + snapshot.read_text())
        plan = self.invoke("read", INSERT="scmi", REMOVE="yes", DISK="slt_enabled", **opts)
        self.assertEqual(plan.returncode, 0, plan.stderr)
        self.assertIn("CDT_PENDING_REBOOT 1", plan.stdout)
        self.assertIn("BASELINE_SOURCE none", plan.stdout)
        self.assertNotIn("BEGIN baseline", plan.stdout)

    def test_sm8750_reports_same_previous_and_missing_baseline_boot(self):
        (self.policy.parent / "policy6").mkdir(exist_ok=True)
        snapshot = self.root / "scmi/drivers/qcom-scmi-ro/perf/snapshot"
        snapshot.parent.mkdir(parents=True)
        snapshot.write_text("0,0,0,64000,0,1000000,0\n")
        baseline = self.root / "persistent/stock-baseline.csv"
        for boot in (BOOT, "prior", ""):
            with self.subTest(boot=boot):
                baseline.write_text(f"# boot_id={boot}\n" + snapshot.read_text())
                result = self.invoke("read", SOC="SM8750", XBL="matched", INSERT="scmi", REMOVE="yes", DISK="slt_enabled")
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("XBL_CDT matched", result.stdout)
                self.assertEqual("CDT_PENDING_REBOOT 1" in result.stdout, boot == BOOT)
                self.assertEqual("BASELINE_PREVIOUS_BOOT 1" in result.stdout, boot == "prior")
                self.assertEqual("BEGIN baseline" in result.stdout, boot != BOOT)

    def test_sm89xx_trial_qos_checks_full_targets_before_load(self):
        self.setup_tri_policies()
        (self.root / "load").write_text("#!/bin/sh\necho WORKER_STARTED\n")
        for soc in ("SM8950P", "SM8975"):
            for insert in ("reject", "mismatch", "accept"):
                with self.subTest(soc=soc, insert=insert):
                    res = self.invoke("load", BOOT, "255", "8", "5", "fixed",
                                      "targets=0:3000000,1:1000000,2:2000000", "fp", SOC=soc,
                                      RELEASE="6.18.32-android17-6-test", INSERT=insert, REMOVE="yes")
                    self.assertEqual(res.returncode == 0, insert == "accept", res.stderr)
                    self.assertEqual("WORKER_STARTED" in res.stdout, insert == "accept")
                    self.assertEqual("QOS_CANDIDATE_FAILED" in res.stderr, insert != "accept")
                    self.assertIn("targets=0-2:1000000,3-5:2000000,6-7:3000000",
                                  (self.root / "insertions").read_text().splitlines()[-1])
                    self.assertFalse((self.session / "stress-qos").exists())
                    self.assertFalse((self.root / "sys/sm8750_stress_qos").exists())
                    for governor in self.policy.parent.glob("policy*/scaling_governor"):
                        self.assertEqual(governor.read_text().strip(), "schedutil")

    def test_unknown_soc_rejected_before_tuning_or_recovery(self):
        for action in ("read", "read_frequencies", "load", "cdt_enable", "cdt_restore", "cdt_recover", "cdt_export_enabled"):
            with self.subTest(action=action):
                res = self.invoke(action, SOC="SM9999")
                self.assertNotEqual(res.returncode, 0)
                self.assertIn("ERROR 当前芯片不支持调校", res.stderr)

    def test_unknown_soc_can_collect_diagnostics_without_a_probe(self):
        res = self.invoke("diagnostics", SOC="SM9999")
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("DIAGNOSTIC_BOOT_ID=" + BOOT, res.stdout)

    def test_failed_unlock_blocks_refresh_and_load_until_retry(self):
        qos = self.session / "stress-qos"
        qos.touch()
        module = self.root / "sys/sm8750_stress_qos"
        module.mkdir(parents=True)
        for action in ("read_frequencies", "load"):
            res = self.invoke(action)
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("ERROR 烤机设置恢复失败", res.stderr)
            self.assertNotIn("FIXED 1", res.stdout)
            self.assertTrue(qos.exists())
        res = self.invoke("read_frequencies", REMOVE="yes")
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("FIXED 1", res.stdout)
        self.assertFalse(qos.exists())
        self.assertFalse(module.exists())

    def test_governor_failure_still_attempts_unlock(self):
        journal = self.session / "stress-governors"
        journal.write_text("0 schedutil\n")
        qos = self.session / "stress-qos"
        qos.touch()
        res = self.invoke("read_frequencies")
        self.assertNotEqual(res.returncode, 0)
        self.assertTrue(journal.exists())
        self.assertFalse(qos.exists())
        governor = self.policy / "scaling_governor"
        governor.write_text("performance\n")
        self.assertEqual(self.invoke("read_frequencies").returncode, 0)
        self.assertEqual(governor.read_text().strip(), "schedutil")
        self.assertFalse(journal.exists())

    def test_recovery_keeps_marker_when_status_is_unreadable(self):
        self.journal.touch()
        self.marker.write_text(BOOT)
        res = self.invoke("cdt_recover", RECOVERY="previous_verified", DISK="unreadable", PAGES="16384")
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("CDT_RECOVERY=previous_verified", res.stdout)
        self.assertEqual(self.marker.read_text(), BOOT)
        (self.root / "boot-id").write_text("22222222-2222-2222-2222-222222222222")
        status = self.invoke("cdt_status", DISK="slt_enabled", PAGES="16384")
        self.assertEqual(status.returncode, 0, status.stderr)
        self.assertNotIn("CDT_PENDING_REBOOT=1", status.stdout)

    def test_standalone_recovery_tracks_verified_disk(self):
        for result, disk, pending in [
            ("previous_verified", "slt_enabled", True),  # restore rolled back
            ("previous_verified", "empty", False),      # enable rolled back
            ("target_verified", "stock", False),        # restore completed
            ("target_verified", "slt_enabled", True),   # enable completed
        ]:
            with self.subTest(result=result, disk=disk):
                self.journal.touch()
                self.marker.write_text(BOOT)
                res = self.invoke("cdt_recover", RECOVERY=result, DISK=disk, PAGES="16384")
                self.assertEqual(res.returncode, 0, res.stderr)
                self.assertEqual(self.marker.exists(), pending)
                status = self.invoke("cdt_status", DISK=disk, PAGES="16384")
                self.assertEqual(status.returncode, 0, status.stderr)
                self.assertEqual("CDT_PENDING_REBOOT=1" in status.stdout, pending)


if __name__ == "__main__":
    unittest.main(verbosity=2)

"""Host-side security & robustness tests for cpr_rails_tool.c. Run with python3 app/src/test/native/test_cpr_rails_tool.py."""

import os
from pathlib import Path
import shlex
import struct
import subprocess
import tempfile
import unittest


TEST_DIR = Path(__file__).resolve().parent
SOURCE = TEST_DIR.parents[1] / "main" / "cpp" / "cpr_rails_tool.c"


def compile_test_binary(source: Path, binary: Path):
    subprocess.run([
        *shlex.split(os.environ.get("CC", "cc")),
        "-std=c17", "-O2", "-Wall", "-Wextra", "-Werror",
        str(source), "-o", str(binary),
    ], check=True)


def build_elf64_single_load(vaddr: int, payload: bytes) -> bytes:
    phoff = 64
    data_off = 128
    ehdr = bytearray(64)
    ehdr[0:7] = b"\x7fELF\x02\x01\x01"
    struct.pack_into("<HHIQQQIHHHHHH", ehdr, 16,
                     2, 183, 1, 0, phoff, 0, 0, 64, 56, 1, 0, 0, 0)
    phdr = struct.pack("<IIQQQQQQ", 1, 4, data_off, vaddr, vaddr, len(payload), len(payload), 8)
    pad = bytes(data_off - len(ehdr) - len(phdr))
    return bytes(ehdr) + phdr + pad + payload


class CprRailsToolTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls._build_dir = tempfile.TemporaryDirectory(prefix="suntuner-cpr-build-")
        cls.addClassCleanup(cls._build_dir.cleanup)
        cls.tool = Path(cls._build_dir.name) / "cpr_rails_tool"
        compile_test_binary(SOURCE, cls.tool)

    def setUp(self):
        self._dir = tempfile.TemporaryDirectory(prefix="suntuner-cpr-test-")
        self.addCleanup(self._dir.cleanup)
        self.root = Path(self._dir.name)
        self.qf = self.root / "qfprom.bin"
        self.qf.write_bytes(bytes(4096))

    def test_shared_fuse_and_margin_rules(self):
        binary = self.root / "cpr_shared_test"
        compile_test_binary(TEST_DIR / "cpr_shared_test.c", binary)
        subprocess.run([binary], check=True, timeout=5)

    def test_wrapping_64bit_elf_vaddr_does_not_hang(self):
        # Previously caused an infinite loop when base_va + sz wrapped UINT64_MAX.
        payload = bytes(4096)
        elf = build_elf64_single_load(0xFFFFFFFFFFFFF000, payload)
        # Pad to >= 4096 bytes so main() passes the minimum XBL size check.
        xbl = self.root / "bad_va_xbl.bin"
        xbl.write_bytes(elf + bytes(max(0, 8192 - len(elf))))
        res = subprocess.run(
            [str(self.tool), str(xbl), str(self.qf)],
            capture_output=True, text=True, timeout=3,
        )
        self.assertEqual(res.returncode, 1)
        self.assertIn("未找到匹配的 CPR 电压表结构", res.stderr)

    def test_qfprom_dir_falls_back_to_qfprom12_without_of_node(self):
        nvmem_dir = self.root / "nvmem"
        (nvmem_dir / "qfprom12").mkdir(parents=True)
        (nvmem_dir / "qfprom12" / "nvmem").write_bytes(bytes(4096))
        # Valid non-matching XBL proves qfprom_load succeeded (reached ELF scan instead of QFPROM error).
        xbl = self.root / "empty_xbl.bin"
        xbl.write_bytes(bytes(8192))
        res = subprocess.run(
            [str(self.tool), str(xbl), str(nvmem_dir)],
            capture_output=True, text=True, timeout=3,
        )
        self.assertEqual(res.returncode, 1)
        self.assertIn("未找到匹配的 CPR 电压表结构", res.stderr)
        self.assertNotIn("无法读取 QFPROM", res.stderr)

    def test_usage_error_returns_exit_2(self):
        res = subprocess.run([str(self.tool)], capture_output=True, text=True)
        self.assertEqual(res.returncode, 2)

    def _build_minimal_80dp(self, chip_family, rail_id, rail_name, **options):
        return self._pack_80dp(chip_family, self._rail_entry(rail_id, rail_name, **options))

    def _rail_entry(self, rail_id: int, rail_name: str,
                            *, slt_uv: int = -10000, fref: int = 700000,
                            ceil_uv: int = 900000, floor_uv: int = 500000,
                            step_uv: int = 4000, fuse_step: int = 8000,
                            func_id: int = 2, corners=(26,), mode_refs=None,
                            vp_max: int = 0x200ff, en_max: int = 0x200ff) -> bytes:
        # Build a valid single-rail BOOT.XBL.3.0 "80dp" binary fixture.
        # Mode payload: 17-byte header + margins + fuses + submode
        mhdr = bytearray(17)
        mhdr[4] = 1   # has_margins
        mhdr[5] = 1   # has_fuses
        mhdr[14] = 0  # has_quot
        mhdr[15] = 1  # nsubs
        mhdr[16] = 1  # has_submodes
        # Margins: count=1, pad=0, 1*23-byte record (rmin=0, rmax=15, fnd=1, om=4000, cm=0, ftc=40000, age=-15000, slt=slt_uv)
        margins = struct.pack("<BBBBBiiiii", 1, 0, 0, 15, 1, 4000, 0, 40000, -15000, slt_uv)
        # Fuses: ff=[1,0,0,0,0], fuse[0] count=1, pad=0, addr=0x221c8990, shift=0, mask=0x3f
        fuses = bytes([1, 0, 0, 0, 0]) + struct.pack("<HBIII", 1, 0, 0x221c8990, 0, 0x3f)
        # Submode: interp=0, freq=0, ceil_uv, floor_uv
        sub = struct.pack("<IIII", 0, 0, ceil_uv, floor_uv)
        refs = mode_refs if mode_refs is not None else [fref] * len(corners)
        self.assertEqual(len(refs), len(corners))
        mode_blob = b"".join(struct.pack("<I", ref) + mhdr[4:] + margins + fuses + sub for ref in refs)

        # VP variant: u16 sz + u16 pad + ver(foundry=5, min=0x10000, max=vp_max) + VP header, corners and mode payloads
        vp_body = struct.pack("<III", 5, 0x10000, vp_max) + bytes([len(corners), 0, 0, 0, 1, *corners]) + mode_blob
        vp_var = struct.pack("<HH", len(vp_body) + 4, 0) + vp_body

        # VP header: rail_id, num_vp=1, vp_en=1, num_aging=0, aging_en=0
        vp_sec = struct.pack("<IBBBB", rail_id, 1, 1, 0, 0) + vp_var

        # Rail cfg (flags[5]): 12-byte rhdr with rhdr[6]=1 + 50-byte name
        rhdr = bytearray(12)
        struct.pack_into("<I", rhdr, 0, rail_id)
        rhdr[5] = 1
        rhdr[6] = 1
        rname_bytes = rail_name.encode("ascii").ljust(50, b"\x00")[:50]
        rcfg_sec = bytes(rhdr) + rname_bytes

        # Enablement (flags[6]): 0x27-byte header + 12-byte ver + 1*12-byte rev_fuse
        en_hdr = bytearray(0x27)
        struct.pack_into("<I", en_hdr, 4, rail_id)
        struct.pack_into("<I", en_hdr, 8, func_id)
        struct.pack_into("<H", en_hdr, 13, 1)  # rev fuse count
        struct.pack_into("<H", en_hdr, 16, step_uv)
        struct.pack_into("<I", en_hdr, 18, fuse_step)
        en_hdr[0x26] = 1
        en_body = bytes(en_hdr) + struct.pack("<III", 5, 0x10000, en_max) + struct.pack("<III", 0x221c8ae4, 24, 0x0f000000)
        en_sec = struct.pack("<H", len(en_body)) + en_body[2:]

        # Rail entry: 0x1e header + 8-byte flags + sections
        flags = bytes([0, 1, 0, 1, 0, 1, 1, 0])
        return bytes(0x1e) + flags + vp_sec + rcfg_sec + en_sec

    def _pack_80dp(self, chip_family, *entries):
        # 10-byte chip header, then one 17-byte directory record per rail.
        offset = 10 + 17 * len(entries)
        directory = bytearray()
        for entry in entries:
            directory.extend(struct.pack("<IIIIB", 1, 0, offset, 0, 1))
            offset += len(entry)
        chip_hdr = struct.pack("<BBII", 0x35, len(entries), offset, 0x1234abcd)
        chip_blk = chip_hdr + directory + b"".join(entries)

        # Outer 80dp container: 12-byte hdr + 1*12-byte chip entry + chip_blk
        chip_off = 24
        total_sz = chip_off + len(chip_blk)
        outer = struct.pack("<4sIBBHIII", b"80dp", total_sz, 1, 1, 0, chip_family, chip_off, len(chip_blk))
        return bytes(0x1000) + outer + chip_blk

    def test_v300_80dp_computes_stock_and_key7_with_cpr_bin_override(self):
        # Set rev=2 at 0x221c8ae4[27:24], volt_fuse=+1 step (+8000 uV) at 0x221c8990[5:0]
        qf_data = bytearray(4096)
        struct.pack_into("<I", qf_data, 0xae4, 2 << 24)
        struct.pack_into("<I", qf_data, 0x990, 1)
        self.qf.write_bytes(bytes(qf_data))

        vplan_mini = self.root / "vplan_mini.img"
        vplan_mini.write_bytes(self._build_minimal_80dp(0xaa, 0x101, "CX", slt_uv=-10000, fref=700000))

        # Build CFGL v2 xbl_config containing length-prefixed "cpr.bin" (+4 mV override on CX row 1)
        payload = struct.pack("<IIIii", 16, 0x101, 1, 4, 4)
        name = b"cpr.bin\x00"
        data_rel = 16 + 28 + len(name)
        cfgl = (
            struct.pack("<4sHHQ", b"CFGL", 2, 1, 0)
            + struct.pack("<IIIIIII", data_rel, len(payload), 0, 0, 0, 0, len(name))
            + name
            + payload
        )
        xcfg = self.root / "xbl_config.img"
        xcfg.write_bytes(cfgl)

        res = subprocess.run(
            [
                str(self.tool), "-", str(self.qf), str(xcfg), "2.0",
                "--vplan-mini", str(vplan_mini), "--soc", "SM8975",
            ],
            capture_output=True, text=True, timeout=3,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        lines = res.stdout.splitlines()
        self.assertTrue(lines[0].startswith("CPR_OK version=2 engine=v300 chip_ver=0x20000 cpr_rev=2 "))
        self.assertIn("cpr_bin_entries=1", lines[0])
        self.assertIn("RAIL id=0x101 name=CX func=2 aging=0 step_uv=4000 modes=1", lines)
        # Math: fref(700000) + fuse(+8000) + om(+4000) + age(-15000) + cpr.bin(+4000) = 701000 -> round_up(4000) = 704 mV
        # Key7: 701000 - 10000 = 691000 -> round_up(4000) = 692 mV
        # Floor: hi - 40000 -> Stock 661000 -> 664 mV; Key7 651000 -> 652 mV
        self.assertIn(
            "MODE id=0x101 idx=0 corner=26 vlvl=256 stock_hi=704 stock_lo=664 key7_hi=692 key7_lo=652 slt_uv=-10000",
            lines,
        )

    def test_v300_zero_padded_raw_cpr_bin_applies_overrides_and_rejects_trailing_garbage(self):
        qf_data = bytearray(4096)
        struct.pack_into("<I", qf_data, 0xae4, 2 << 24)
        struct.pack_into("<I", qf_data, 0x990, 1)
        self.qf.write_bytes(bytes(qf_data))

        vplan_mini = self.root / "vplan_mini.img"
        vplan_mini.write_bytes(self._build_minimal_80dp(0xad, 0x101, "CX", slt_uv=-10000, fref=700000))

        def make_cfgl(payload: bytes) -> Path:
            name = b"/cpr.bin"
            data_rel = 16 + 28 + len(name)
            cfgl = (
                struct.pack("<4sHHQ", b"CFGL", 2, 1, 0)
                + struct.pack("<IIIIIII", data_rel, len(payload), 0, 0, 0, 0, len(name))
                + name
                + payload
            )
            p = self.root / f"xcfg_{len(payload)}_{payload[-1]}.img"
            p.write_bytes(cfgl)
            return p

        # 4096-byte page-padded raw 16-byte /cpr.bin (matching SM8950 hongkong format):
        # 2 active records (+8 mV on CX row 1, 0 mV on MX row 2) followed by zero padding.
        padded = struct.pack("<IIiiIIii", 0x101, 1, 8, 8, 0x100, 2, 0, 0).ljust(4096, b"\x00")
        xcfg_good = make_cfgl(padded)
        res = subprocess.run(
            [
                str(self.tool), "-", str(self.qf), str(xcfg_good), "1.0",
                "--vplan-mini", str(vplan_mini), "--soc", "SM8950",
            ],
            capture_output=True, text=True, timeout=3,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        lines = res.stdout.splitlines()
        self.assertIn("cpr_bin_entries=2", lines[0])
        # fref(700000) + fuse(+8000) + om(+4000) + age(-15000) + cpr.bin(+8000) = 705000 -> 708 mV; Key7 -> 696 mV
        self.assertIn(
            "MODE id=0x101 idx=0 corner=26 vlvl=256 stock_hi=708 stock_lo=668 key7_hi=696 key7_lo=656 slt_uv=-10000",
            lines,
        )

        # Trailing non-zero garbage after zero padding must be rejected (0 overrides applied).
        corrupt = bytearray(padded)
        corrupt[-1] = 0x5a
        xcfg_bad = make_cfgl(bytes(corrupt))
        res_bad = subprocess.run(
            [
                str(self.tool), "-", str(self.qf), str(xcfg_bad), "1.0",
                "--vplan-mini", str(vplan_mini), "--soc", "SM8950",
            ],
            capture_output=True, text=True, timeout=3,
        )
        self.assertEqual(res_bad.returncode, 0, res_bad.stderr)
        self.assertIn("cpr_bin_entries=0", res_bad.stdout.splitlines()[0])

    def _run_sm8950(self, mini, full=None, revision="1.0"):
        mini_path = self.root / "mini.img"
        mini_path.write_bytes(mini)
        args = [self.tool, "-", self.qf, "-", revision, "--soc", "SM8950", "--vplan-mini", mini_path]
        if full is not None:
            full_path = self.root / "full.img"
            full_path.write_bytes(full)
            args.extend(["--vplan", full_path])
        return subprocess.run(args, capture_output=True, text=True, timeout=3)

    def test_v300_requires_both_revision_matches(self):
        for vp_max, en_max in [(0x200ff, 0x30000), (0x30000, 0x200ff), (0x200ff, 0x200ff)]:
            image = self._build_minimal_80dp(0xad, 0x101, "CX", vp_max=vp_max, en_max=en_max)
            for revision in ("1.0", "2.255"):
                res = self._run_sm8950(image, revision=revision)
                self.assertEqual(res.returncode, 0, res.stderr)
            for revision in ("0.9", "3.0", "unknown", "2.0invalid"):
                with self.subTest(vp_max=vp_max, en_max=en_max, revision=revision):
                    res = self._run_sm8950(image, revision=revision)
                    self.assertEqual(res.returncode, 1)
                    self.assertNotIn("CPR_OK", res.stdout)

    def test_v300_rejects_missing_revision_without_legacy_fallback(self):
        mini = self.root / "mini.img"
        mini.write_bytes(self._build_minimal_80dp(0xad, 0x101, "CX"))
        for args in ([], ["-", "3.0"]):
            with self.subTest(args=args):
                res = subprocess.run(
                    [self.tool, self.root / "unused-xbl", self.qf, *args,
                     "--vplan-mini", mini, "--soc", "SM8950"],
                    capture_output=True, text=True, timeout=3,
                )
                self.assertEqual(res.returncode, 1)
                self.assertIn("vplan", res.stderr)
                self.assertNotIn("CPR_OK", res.stdout)

    def test_v300_requires_matching_bx_mxg_pair(self):
        mxg = self._build_minimal_80dp(0xad, 0x10a, "MXG")
        bx = self._build_minimal_80dp(0xad, 0x112, "BX", fref=800000)
        mismatch = self._build_minimal_80dp(0xad, 0x112, "BX", corners=(27,))
        extra = self._build_minimal_80dp(0xad, 0x112, "BX", corners=(26, 27))
        pair = self._run_sm8950(mxg, bx)
        self.assertEqual(pair.returncode, 0, pair.stderr)
        self.assertIn("MODE id=0x10a idx=0 corner=26 vlvl=256 stock_hi=792 stock_lo=792 key7_hi=780", pair.stdout)
        for case, mini, full in [
            ("missing BX", mxg, None), ("missing MXG", bx, None),
            ("truncated BX", mxg, bx[:-1]), ("different corners", mxg, mismatch),
            ("different mode counts", mxg, extra),
        ]:
            with self.subTest(case=case):
                res = self._run_sm8950(mini, full)
                self.assertEqual(res.returncode, 1)
                self.assertNotIn("CPR_OK", res.stdout)

    def test_v300_couples_against_final_next_mode_and_rounds_both_rails(self):
        mxg = self._build_minimal_80dp(0xad, 0x10a, "MXG", corners=(26, 27), fref=600000)
        bx = self._build_minimal_80dp(0xad, 0x112, "BX", corners=(26, 27), mode_refs=(600000, 900000))
        result = self._run_sm8950(mxg, bx)
        self.assertEqual(result.returncode, 0, result.stderr)
        # The upper MXG mode rises to 892/880. The lower BX floor must reach
        # 662/650, or 664/652 after rounding to the 4 mV PMIC step.
        for rid in ("0x112", "0x10a"):
            self.assertIn(f"MODE id={rid} idx=0 corner=26 vlvl=256 stock_hi=664 stock_lo=664 "
                          "key7_hi=652 key7_lo=652", result.stdout)
        self.assertIn("MODE id=0x10a idx=1 corner=27 vlvl=288 stock_hi=892 stock_lo=892 key7_hi=880",
                      result.stdout)

    def test_v300_rejects_infeasible_coupling_after_limits_and_rounding(self):
        for case, mxg_args, bx_args in [
            ("MXG below BX", dict(ceil_uv=760000), dict(fref=800000)),
            ("gap above 230 mV", dict(fref=900000), dict(fref=600000, ceil_uv=640000)),
            ("MXG step exceeds ceiling", dict(ceil_uv=791000), dict(fref=800000, step_uv=5000)),
            ("only Key 7 exceeds MXG ceiling", dict(ceil_uv=760000), dict(slt_uv=100000)),
        ]:
            with self.subTest(case=case):
                mxg = self._build_minimal_80dp(0xad, 0x10a, "MXG", **mxg_args)
                bx = self._build_minimal_80dp(0xad, 0x112, "BX", **bx_args)
                res = self._run_sm8950(mxg, bx)
                self.assertEqual(res.returncode, 1, res.stdout)
                self.assertNotIn("CPR_OK", res.stdout)

    def test_v300_bad_key7_pair_does_not_discard_independent_rail(self):
        image = self._pack_80dp(
            0xad,
            self._rail_entry(0x101, "CX"),
            self._rail_entry(0x10a, "MXG", ceil_uv=760000),
            self._rail_entry(0x112, "BX", slt_uv=100000),
        )
        result = self._run_sm8950(image)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("MODE id=0x101 ", result.stdout)
        self.assertNotIn("id=0x10a ", result.stdout)
        self.assertNotIn("id=0x112 ", result.stdout)

    def test_v300_keeps_independent_rails_when_pair_incomplete(self):
        cx = self._build_minimal_80dp(0xad, 0x101, "CX")
        for rid, name in [(0x10a, "MXG"), (0x112, "BX")]:
            res = self._run_sm8950(cx, self._build_minimal_80dp(0xad, rid, name))
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertIn("RAIL id=0x101 ", res.stdout)
            self.assertNotIn(f"id={rid:#x} ", res.stdout)

    def test_v300_truncated_or_malformed_80dp_fails_cleanly(self):
        good = self._build_minimal_80dp(0xad, 0x104, "VDDA", slt_uv=-25000)
        for cut in (0x1008, 0x1018, 0x1040, len(good) - 5):
            with self.subTest(cut=cut):
                res = self._run_sm8950(good[:cut])
                self.assertEqual(res.returncode, 1)


if __name__ == "__main__":
    unittest.main(verbosity=2)

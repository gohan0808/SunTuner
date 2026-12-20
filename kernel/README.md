# Kernel modules

The sources and Kbuild Makefile live in `src/`. The APK packages the
modules listed in Gradle from `prebuilt/`, grouped by SoC family and, for
SM8850 and SM8950/SM8975 (`sm89xx`), by GKI generation and page size. Gradle
keeps that directory structure under `assets/backend/modules/`. Each module
uses the same filename across builds, with the platform and ABI identified by
its directory. The modules are distributed under [GPL-2.0-only](COPYING).

To rebuild, use the prepared ARM64 kernel build tree for the target device, including its symbol versions. Point `SCMI_PROTOCOL_DIR` at the matching kernel source directory containing `drivers/firmware/arm_scmi/protocols.h`.

```sh
make -C "$KDIR" M="$PWD/kernel/src" ARCH=arm64 LLVM=1 \
  SCMI_PROTOCOL_DIR="$KERNEL_SOURCE/drivers/firmware/arm_scmi" modules
```

Place the built modules in the matching prebuilt directory.

| Platform | Directory under `prebuilt/` |
| --- | --- |
| SM8750 | `sm8750/` |
| SM8850 Android 16 GKI generation 5, 4 KB | `sm8850/android16-5-4k/` |
| SM8850 Android 16 GKI generation 6, 4 KB (build 15865446) | `sm8850/android16-6-4k/` |
| SM8950 / SM8975 Android 17 GKI generation 5, 4 KB | `sm89xx/android17-5-4k/` |

For SM8850 and SM8850P on 4 KB Android 16 kernels in the 6.12 series,
generations 5 and 6 select their matching modules. Other numeric generations
can try the nearest packaged generation (5 below the range, 6 above it).
For SM8950, SM8975 and their P variants on 4 KB Android 17 kernels in the
6.18 series, the original `6.18.*-android17-5-*` pattern remains exact,
including vendor patch suffixes. SM8850 retains the analogous 5 and 6 patterns.
Other numeric SM89xx builds, including releases ending in `-android17-5`
without a following dash, can try generation 5. CDT stays standalone for trials,
so enabling or restoring CDT does not depend on a trial module.

If a trial SCMI read fails before or after a benchmark, the app keeps the CPU
results without an estimated voltage. Device checks and cleanup remain mandatory.
The app validates the SCMI table against CPU frequencies and the power model.
On SM89xx it checks all three domains and reads back the full QoS target list.
QoS is tried only for an explicit fixed-frequency run. If loading or parameter
readback fails, the run is cancelled and system mode is selected. Refresh to
retry. Other platforms retain their own matching rules.

Package the SCMI and QoS modules as `qcom-scmi-ro.ko` and
`stress-qos.ko` respectively. Pass `SUN_TUNER_PLATFORM=sm8850` for SM8850
builds or `SUN_TUNER_PLATFORM=sm89xx` for SM8950/SM8975 builds. The SM8750
directory also contains `acd-observer.ko` and `pvc-corr-ro.ko`.

The SM8850 generation 5 modules use [Android common kernel b2a876903b49](https://android.googlesource.com/kernel/common/+/b2a876903b495c444a94b16f50d1463ffe953957)
with the ARM64 GKI configuration and Android Clang r536225. The symbol
versions come from the exported-symbol CRCs in that revision's
`gki/aarch64/abi.stg`. Both modules carry the generation 5
`module_layout` CRC `0xe976b219`.

The SM8950 / SM8975 (`sm89xx`) Android 17 generation 5 modules use
[Android common kernel b618330f8cb6](https://android.googlesource.com/kernel/common/+/b618330f8cb6697479b6146f2b41383978b7e9c1)
(`android17-6.18-2026-09`) with the 4 KB ARM64 GKI configuration (`CONFIG_CFI`,
`CONFIG_CFI_ICALL_NORMALIZE_INTEGERS`, `CONFIG_DYNAMIC_SCS`,
`CONFIG_EXTENDED_MODVERSIONS`). Symbol versions come from that revision's
`gki/aarch64/abi.stg`, and both modules carry the generation 5 `module_layout`
CRC `0x60801db3` matching `6.18.21-android17-5-g805aa6adea19-abogki576585092-4k`.
`qcom-scmi-ro.ko` supports SCMI PERF v4.x, dynamic multi-domain enumeration
(up to 8 domains), and a `bin_attribute` snapshot reader for tables exceeding
4 KB; `stress-qos.ko` adds a multi-cluster `targets` parameter
(`"<first>-<last>:<khz>,..."`) alongside the legacy `pdp0_khz`/`pdp1_khz`
parameters.

On SM8950 / SM8975 (`pdp.img`), PDP exposes three CPU SCMI PERF domains with
the same power formula `floor(C × frequency_kHz × voltage_mV² / 1,000,000,000)`
on a 4 mV grid and non-monotonic domain IDs: domain `0` (`policy6`, `cpu6–7`,
Prime) with `C = 150`, domain `1` (`policy0`, `cpu0–2`, Little) with `C = 75`,
and domain `2` (`policy3`, `cpu3–5`, Mid) with `C = 100`.

The controller recognizes the legacy internal module and driver names
in the existing prebuilts. The ACD observer and PVC probe use SM8750 firmware addresses.

For SM8845 on OPD2515 with the Android 15 GKI build based on
[5d4cdf2ffe45](https://android.googlesource.com/kernel/common/+/5d4cdf2ffe45),
the controller reuses only the 4 KB SCMI reader from the SM8750 directory.
The SCMI protocol headers and all imported symbol CRCs match that kernel.
On OPD2515 firmware 17.0.1.201, PDP computes SCMI power in µW as
`floor(C × frequency_kHz × voltage_mV² / 1,000,000,000)`.
The internal CDB entry `K_DMIPS_HZ` in that image supplies `C = 100` for
PDP0 and `C = 150` for PDP1. An OPD2515 capture with build fingerprint
`B.390ad9a-1281655-12dd9f7` instead matches `100 / 136` across all 32 rows.
The app reverses both supported models on the 4 mV grid and uses the
unique model that reproduces every original SCMI power value. If no
unique model matches, it shows frequency and estimated power. A stored
baseline must also pass using the current model.

### Read-only SMEM item 473

All supported SoCs can probe the boot plan on 4 KiB ARM64 kernels. The
controller selects the reader by kernel line, independently of CPU SCMI,
QoS and CDT eligibility. The directory names identify existing ABI groups.
Normal kernel signature and symbol version checks still apply.

| Kernel | Module directory | Source revision | module_layout CRC | qcom_smem_get CRC |
| --- | --- | --- | --- | --- |
| Android 15, 6.6 | sm8750 | e1b346b6b4f4 | 0x4e276f37 | 0x5899664c |
| Android 16, 6.12, generations up to 5 | sm8850/android16-5-4k | b2a876903b49 | 0xe976b219 | 0x869bde71 |
| Android 16, 6.12, generations from 6 | sm8850/android16-6-4k | 242e1a07f878 | 0x797f2b3e | 0x869bde71 |
| Android 17, 6.18 | sm89xx/android17-5-4k | b618330f8cb6 | 0x60801db3 | 0xeeffa750 |

To rebuild, use the matching GKI configuration and symbol versions. The
6.6 build uses the PJZ110 vendor export. For 6.12 and 6.18, use the GKI
exports from the revision's `gki/aarch64/abi.stg` and build
`drivers/soc/qcom/smem.o` with `CONFIG_QCOM_SMEM=m` in the same tree.
Supply the matching `qcom_smem_get` export via `KBUILD_EXTRA_SYMBOLS`
if it is absent from the kernel's Module.symvers. Use the CRC generated
by that build in `drivers/soc/qcom/.smem.o.cmd`.

```sh
make -C "$KDIR" M="$PWD/kernel/src" ARCH=arm64 LLVM=1 \
  SUN_TUNER_PLATFORM=smem473 KBUILD_EXTRA_SYMBOLS="$SMEM_SYMVERS" modules
llvm-strip --strip-debug kernel/src/sm8750_smem473_ro.ko \
  -o "kernel/prebuilt/$MODULE_DIR/smem473-ro.ko"
```

The module takes a single snapshot of item 473 (up to 16 KiB). The
controller reads root-only parameters and unloads only its own instance.
The app accepts version 2 direct rows matching the local firmware's rail
ID, mode count, corners and voltage grid. Unsupported or ambiguous rails
keep the firmware model. Only non-aging EBI and MXC levels that distinguish
the two plans contribute direct evidence of Key 7 activation.

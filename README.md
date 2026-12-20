# SunTuner

[简体中文](README.zh-CN.md)

SunTuner is an Android root app for Qualcomm Snapdragon flagship SoCs (**SM8750 / SM8750P / SM8845 / SM8850 / SM8850P / SM8950 / SM8950P / SM8975 / SM8975P**) that provides boot-time undervolting via CDT, CPU and system power-rail voltage-plan inspection, frequency-locked stress testing, compatibility diagnostics, and crash-log inspection. The first verified device is the **OnePlus 13 (PJZ110, `sun`)**.

## Features

- **Voltage Plan (CPU & System Power Rails)**:
  - Reads multi-cluster CPU SCMI voltage plans (dual-cluster 6+2 and tri-cluster 3+3+2) on compatible kernels with a combined frequency–voltage chart, per-frequency table, and stock vs. undervolt delta comparison using a pre-flash baseline.
  - Parses read-only chip fuses (QFPROM) and active-slot firmware (`xbl` / `xbl_config`, plus `vplan_mini` / `vplan` on SM8950 / SM8975) directly on **SM8750 / SM8750P / SM8845 / SM8850 / SM8950 / SM8975** to display stock and Key 7 voltage tables for system power rails (**EBI, GFX, GMXC/MXG, BX, CX, MX, MXC, MMCX, DISP, NSP1, NSP2, MSS, LCX, LMX**) with no pre-saved baseline required.
  - On supported 4 KiB kernels, SunTuner probes SMEM item 473 and displays matching boot voltages per rail. Unsupported rails keep the firmware estimate. These values describe the boot plan and do not track live voltage.
- **Boot-Time CDT Undervolting & Recovery**:
  - Backs up the stock `cdt` partition, writes **Platform Key 7 = 1** with direct read-back verification and rollback recovery, and restores the original backup in-app or from a user-selected file.
  - Supports v5/v6, empty (all-zero) firmware-template, and compact 9-byte v6 CDT layouts. When kernel write protection blocks in-OS writes, exports a device-matched CDT image for external flashing.
- **Stress Testing & Frequency Locking**:
  - Runs selectable-core OpenBLAS workloads (`mixed`, `int`, `fp`) with system, max, or fixed frequency modes (requesting both min and max limits and reporting the applied range), plus PMU clock and PMIC readback on supported kernels.
- **Compatibility Check & Diagnostics**:
  - Checks root access, CDT layout, kernel write protection (such as `baseband_guard`), and module availability, and exports a diagnostic ZIP (`uefi`, `xbl`, `xbl_config`, optional `vplan` / `vplan_mini`, kernel config, and check logs).
- **Crash Log Inspection**:
  - Collects, views, exports, and cleans OPlus `critical.log`, `pstore` (`ramoops`), `last_kmsg`, and boot-reason records while filtering out normal reboots and stale minidump flags.
- **UI, Languages & Updates**:
  - Material 3 interface with light/dark/system themes and selectable accent colors.
  - Localized in 7 languages (**English, 简体中文, 繁體中文, 日本語, 한국어, Русский, Español**), with Android 13+ per-app language support.
  - Checks GitHub Releases for updates and verifies package identity, version, and signature before opening the installer.

## How it works

Rerunning the firmware's ACD calibration from Android could cut the measured CPU clock roughly in half at some frequency points because the routine was designed for early boot; re-entering it at runtime could apply an oversized delay code that stretched the clock.

SunTuner uses the stock boot-time calibration path instead. When enabling undervolting from stock, it backs up the `cdt` partition, writes **Platform Key 7 = 1**, and verifies the write. On reboot, the firmware runs SLT and ACD during early boot and computes the voltage plan for each frequency and power rail. To undo the change, restore the original CDT in the app and reboot.

## What we measured

On the OnePlus 13 (PJZ110), the CPU voltage plan inferred from SCMI dropped **8–12 mV across all 32 frequency points**. At **1,996.8 MHz** on CPU0–5, PMIC digital readback dropped from **624 to 612 mV** while the measured clock stayed near **1,996.8 MHz**. Some low-frequency PMIC readings stayed unchanged. PMIC and clock measurements cover selected points.

## Risks and caveats

- **Root required**: Requires root access (`su`) on Android 11+ (`minSdk = 30`).
- **System-wide voltage impact**: Enabling **Platform Key 7 = 1** triggers the firmware's boot-time undervolting path, which lowers not only CPU cores but also **EBI (memory interface), GFX/GMXC (GPU), CX/MX, and other shared power rails**. This can cause instability (app crashes, freezes, graphical artifacts, or random reboots) and stacks with GPU DTB level changes (such as KonaBess). If instability occurs, restore the original CDT and reboot.
- **Partition write protection**: If your kernel enforces block partition write protection (such as `baseband_guard`), the app cannot write directly to `cdt` from Android. It preserves your stock backup and lets you download the generated CDT image from the write-failure prompt so you can flash it externally and restore it later.

## Build and test

Requires **JDK 21**, **Android SDK 37** (`compileSdk = 37`, `targetSdk = 36`, Build Tools `36.0.0`), and **NDK `27.3.13750724`**.

```sh
# Shell syntax and host-side native C test suites
python3 app/src/test/native/run_all.py

# JVM unit tests
./gradlew :app:testDebugUnitTest

# Build and lint arm64-v8a Release APK
./gradlew :app:assembleRelease :app:lintRelease
python3 app/src/test/release/test_release.py
```

Sign the Release APK before installing. Use `-PsideBySideTest=true` to build a side-by-side test package (`.test` application ID suffix). See [kernel/README.md](kernel/README.md) for kernel modules and build instructions, and [CHANGELOG.md](CHANGELOG.md) for release history.

## Licenses

SunTuner userspace code is licensed under [Apache-2.0](LICENSE). The kernel modules are licensed under [GPL-2.0-only](kernel/COPYING), and OpenBLAS retains its [BSD-3-Clause notices](app/src/main/assets/licenses/OpenBLAS.txt).

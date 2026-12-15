# SunTuner

[简体中文](README.zh-CN.md)

SunTuner is an Android root app for CPU undervolting, frequency locking, and stress testing. The first verified device is the **OnePlus 13 (PJZ110, `sun`)**.

## How it works

We found that rerunning the firmware's ACD calibration from Android could cut the measured CPU clock roughly in half at some frequency points. The firmware trace showed that the routine was designed to run early in boot. Running it again later could apply a delay setting that stretched the clock.

SunTuner uses the original boot-time calibration. When you first enable undervolting from stock, it backs up the CDT partition, writes **Platform Key 7 = 1**, and verifies the write. On reboot, the firmware runs SLT and ACD and calculates the voltage for each frequency. To undo the change, restore the original CDT in the app and reboot.

## What we measured

On the OnePlus 13, the voltage plan inferred from SCMI dropped **8–12 mV across all 32 frequency points**. At **1,996.8 MHz** on CPU0–5, PMIC digital readback dropped from **624 to 612 mV**, while the measured clock stayed near **1,996.8 MHz**. Some low-frequency PMIC readings stayed the same. PMIC and clock measurements cover selected points.

The app can pin stress workers to selected cores and show PMU clocks and PMIC readings. During a fixed-frequency test it requests both frequency limits and reports the range the system actually applies.

## Risks and caveats

- Enabling **Platform Key 7 = 1** triggers the firmware's boot-time undervolting and calibration path, which does not affect CPU cores alone—it also lowers **EBI (memory interface), GFX (GPU), and other shared power rails**, which can cause system instability (such as app crashes, freezes, graphical glitches, or random reboots). If instability occurs, restore the original CDT and reboot.
- If your kernel enforces block partition write protection (such as `baseband_guard` in some custom kernels), the app cannot write directly to the `cdt` partition from Android. The app still keeps the original backup and lets you download the CDT image built for your device from the write-failure prompt so you can flash it through another channel and restore it later.

## Build

Use Android SDK 36 and NDK 27.3.13750724.

```sh
./gradlew :app:assembleRelease :app:lintRelease
```

Sign the Release APK before installing. The repository includes the [kernel modules and build instructions](kernel/README.md).

SunTuner userspace code is [Apache-2.0](LICENSE). The kernel modules are [GPL-2.0-only](kernel/COPYING), and OpenBLAS retains its [BSD-3-Clause notices](app/src/main/assets/licenses/OpenBLAS.txt).

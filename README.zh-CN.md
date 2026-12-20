# SunTuner

[English](README.md)

SunTuner 是一款面向高通旗舰平台（**SM8750 / SM8750P / SM8845 / SM8850 / SM8850P / SM8950 / SM8950P / SM8975 / SM8975P**）的 Android Root 调校与观测工具，支持基于 CDT 的冷启动降压、CPU 与系统电源轨电压计划查看、锁频烤机、兼容性诊断与崩溃日志管理。首个实机验证的机型是 **一加 13（PJZ110，平台代号 `sun`）**。

## 主要功能

- **电压计划（CPU 与系统电源轨）**：
  - 在兼容内核上读取多簇 CPU（双簇 6+2 及三簇 3+3+2）的 SCMI 电压计划，提供合并频率–电压曲线图与逐频点明细；刷入前自动保存原厂基线，重启后展示前后对比与降幅。
  - 在 **SM8750 / SM8750P / SM8845 / SM8850 / SM8950 / SM8975** 上直接从芯片只读熔丝（QFPROM）与活动槽位固件（`xbl` / `xbl_config` 以及 SM8950/SM8975 的 `vplan_mini` / `vplan`）解析 **EBI、GFX、GMXC/MXG、BX、CX、MX、MXC、MMCX、DISP、NSP1、NSP2、MSS、LCX、LMX** 等系统电源轨的原厂与 Key 7 电压计划，无需提前保存基线。
  - 在兼容的 4 KiB 内核上自动探测 SMEM 473，逐轨校验并优先显示本次启动的电压计划。无法读取或校验不通过的轨继续显示固件计算值。启动计划不代表实时电压。
- **CDT 冷启动降压与安全恢复**：
  - 自动备份原厂 `cdt` 分区，写入 **Platform Key 7 = 1** 并采用绕过页缓存的直接读回校验，支持异常写入回滚恢复以及从备份或外部文件还原原厂分区。
  - 兼容 v5/v6、全零原厂模板及 9 字节紧凑 v6 CDT 布局；在内核启用分区写保护无法直接写入时，保留原厂备份并支持导出本机 CDT 镜像供外部刷入。
- **锁频与多核烤机**：
  - 支持按簇选核运行 OpenBLAS 负载（`mixed` / `int` / `fp`），支持系统默认、最高频与固定锁频模式（锁频同时请求上下限并回显实际生效范围），在兼容内核上实时显示 PMU 实测主频与 PMIC 回读。
- **兼容性检测与诊断导出**：
  - 检测 Root 权限、CDT 分区布局、内核写保护状态（如 `baseband_guard`）与模块支持情况，并可一键导出包含检测日志、活动槽 `uefi` / `xbl` / `xbl_config`（以及 SM8950/SM8975 上的 `vplan` / `vplan_mini`）与可读内核配置的诊断压缩包。
- **崩溃日志管理**：
  - 统一收集、查看、导出与清理 OPlus `critical.log`、`pstore`（`ramoops`）、`last_kmsg` 及系统重启原因，并结合关机记录与 minidump 时效过滤正常重启误报。
- **界面、多语言与应用内更新**：
  - Material 3 界面，支持跟随系统/浅色/深色模式与多套主题主色切换。
  - 支持 7 种语言（**English、简体中文、繁體中文、日本語、한국어、Русский、Español**），兼容 Android 13 及以上单应用语言设置。
  - 内置 GitHub Release 更新检查，安装前校验包名、版本、签名与文件完整性。

## 降压原理

早期在 Android 运行态直接重跑固件 ACD 校准时，部分频点的实测主频会掉到约一半；固件反汇编表明该校准流程仅面向开机早期设计，运行态重入可能写入偏大延迟码导致时钟延展。

SunTuner 改走原厂启动校准路径：从原厂状态首次开启时先备份 `cdt` 分区，写入 **Platform Key 7 = 1** 并回读校验；重启后由固件在早期启动阶段执行 SLT 与 ACD，自行计算 CPU 各频点及系统电源轨电压。需要撤销时在 App 内还原原厂 CDT 并重启即可。

## 实测数据

在一加 13（PJZ110）上，两簇共 **32 个 CPU 频点**由 SCMI 推算出的计划电压均下降 **8–12 mV**。以 CPU0–5 的 **1,996.8 MHz** 为例，PMIC 数字回读从 **624 mV 降至 612 mV**，实测主频仍维持在 **1,996.8 MHz** 附近；部分低频档 PMIC 回读保持原值（PMIC 与主频为抽样频点实测）。

## 风险与注意事项

- **权限与系统要求**：需要 Root 权限（`su`），最低支持 Android 11（`minSdk = 30`）。
- **全域电压影响**：启用 **Platform Key 7 = 1** 走的是固件内置启动降压流程，影响范围不仅限于 CPU 核心，还会同步降低 **EBI（内存接口）、GFX / GMXC（GPU）、CX / MX 及其他共享电源轨**电压，且会与修改 `vendor_boot` 调整 GPU 档位的方案（如 KonaBess）叠加，可能引发应用闪退、卡死、花屏或随机重启。如遇不稳定，请还原原厂 CDT 并重启。
- **内核分区写保护**：若当前内核启用了块设备写保护（如部分第三方内核自带的 `baseband_guard`），App 无法在系统内直接写入 `cdt` 分区。此时 App 会保留原厂备份，并允许在写入失败提示中下载为本机生成的 CDT 镜像通过其它渠道刷入，后续仍可还原。

## 构建与测试

需要 **JDK 21**、**Android SDK 37**（`compileSdk = 37`，`targetSdk = 36`，Build Tools `36.0.0`）和 **NDK `27.3.13750724`**。

```sh
# Shell 语法检查与原生 C 工具测试
python3 app/src/test/native/run_all.py

# JVM 单元测试
./gradlew :app:testDebugUnitTest

# 构建并检查 arm64-v8a Release APK
./gradlew :app:assembleRelease :app:lintRelease
python3 app/src/test/release/test_release.py
```

Release APK 需签名后安装；如需构建并存测试版，可附加 `-PsideBySideTest=true`（包名后缀 `.test`）。内核模块与构建说明见 [kernel/README.md](kernel/README.md)，版本更新记录见 [CHANGELOG.md](CHANGELOG.md)。

## 开源协议

SunTuner 自有用户态代码采用 [Apache-2.0](LICENSE)，内核模块采用 [GPL-2.0-only](kernel/COPYING)，OpenBLAS 保留 [BSD-3-Clause 声明](app/src/main/assets/licenses/OpenBLAS.txt)。

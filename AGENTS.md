# SunTuner 仓库约束与开发指南

## 项目概览

SunTuner 是一款面向高通旗舰平台（SM8750 / SM8750P / SM8845 / SM8850 / SM8850P / SM8950 / SM8950P / SM8975 / SM8975P）的 Android Root 调校与观测应用，采用 Kotlin + Jetpack Compose（Material 3）前端、POSIX Shell + C 原生后端工具以及按平台分目录打包的预编译内核模块。

## 目录结构

- `app/src/main/java/io/washy/sm8750/tuner/`：应用逻辑（平台配置与多簇拓扑模型 `PlatformProfile.kt`、CDT 状态模型、CPU SCMI 电压计划、CPR 系统电源轨解析、崩溃日志解析与存储、多语言切换、应用内更新校验、Root 后端调用）与 `ui/` 下的 Compose 页面。
- `app/src/main/assets/backend/`：Root 执行脚本（`controller.sh`、`crash_logs.sh`）。
- `app/src/main/cpp/`：由 Gradle 调用 NDK 编译并打包进 `assets/backend/` 的 arm64 原生二进制：
  - `cdt_tool.c` + `cdt_fdt.c`：CDT 分区识别、备份校验、Key 7 写入/构建与恢复；
  - `cpr_rails_tool.c`：只读解析活动槽位 `xbl` / `xbl_config`（以及 BOOT.XBL.3.0 的 `vplan_mini` / `vplan`）与 QFPROM 熔丝，计算系统电源轨原厂与 Key 7 电压表；
  - `crash_log_filter.c`：面向厂商 `critical.log` 的原子过滤与替换工具；
  - `load.c` + `openblas/`：多核压力测试工作进程。
- `app/src/main/res/`：7 套语言资源（`values/` 默认英文，及 `values-b+zh+Hans/`、`values-b+zh+Hant/`、`values-ja/`、`values-ko/`、`values-ru/`、`values-es/`）。
- `app/src/test/java/`：JVM 单元测试（CDT 写失败、CPR 电源轨解析、崩溃日志过滤、多语言、后端错误本地化、更新校验等）。
- `app/src/test/native/`：主机端原生 C 工具与 Shell 语法测试套件（统一入口 `run_all.py`）。
- `kernel/`：内核模块源码（`src/`）、预编译产物（`prebuilt/`）与构建说明（`README.md`，GPL-2.0-only）。

## 构建环境与验证命令

- 工具链要求：**JDK 21**、Android SDK **`compileSdk = 37`**（`platforms;android-37.0`）、`targetSdk = 36`、`minSdk = 30`、`build-tools;36.0.0`、**NDK `27.3.13750724`**。
- 修改代码后按改动范围运行以下验证：

```sh
# 1. Shell 语法检查与原生 C 工具测试（CDT / CPR 电源轨 / 崩溃日志过滤）
python3 app/src/test/native/run_all.py

# 2. JVM 单元测试
./gradlew :app:testDebugUnitTest

# 3. Release 构建与 Lint 检查（arm64-v8a，需要签名后安装）
./gradlew :app:assembleRelease :app:lintRelease
```

- 如需安装并存测试包，可附加 `-PsideBySideTest=true`（包名后缀 `.test`）。

## 工程与安全约束

- **CDT 分区安全**：启用降压前必须先备份原厂分区并落盘同步；写入后通过绕过页缓存的方式直接读回校验，并保留异常中断/损坏回滚恢复能力。严禁在未确认活动槽位模板或布局时对未知设备执行写操作；遇到内核分区写保护（如 `baseband_guard`）时须保留原厂备份并支持导出本机 CDT 镜像。
- **只读与原子写入**：`cpr_rails_tool` 严格保持只读，不得写入任何块设备、sysfs 或硬件寄存器；`crash_log_filter` 修改系统/厂商日志时必须拒绝符号链接、持锁校验并原子替换，保留原文件属主、权限与 SELinux 上下文。
- **应用内更新安全**：下载的更新 APK 须转存至应用私有目录并校验包名、版本号、签名与完整性后再调起系统安装器。
- **多语言与错误映射**：新增或修改任何用户可见文案，以及 `BackendErrorLocalizer.kt` 中的后端错误映射时，必须同步更新全部 7 套 `strings.xml`（保持 `bundle.language.enableSplit = false`）。
- **内核模块一致性**：增删或移动 `kernel/prebuilt/` 模块时，须同步更新 `app/build.gradle.kts` 的 `backendModules`、`controller.sh` 加载逻辑及 `kernel/README.md`。

## 代码提交与发布日志

- 新提交使用英文 Conventional Commits。标题采用 `type(scope): summary`，正文也使用英文。标题概括实际功能或修复，避免仅写发布动作和版本号。合并外部贡献时保留原作者信息与贡献记录。
- 用户要求提交或推送代码时，必须先检查本次准备提交或推送的改动，如有用户可感知的功能或修复，同步更新根目录的 `CHANGELOG.md`，并将日志与代码一并提交、推送。提交说明和聊天里的摘要不能代替仓库里的发布日志。
- 沿用现有中文要点格式，只写用户能感知的功能与修复。代码风格、内部重构、测试过程、构建流程和文档维护记录留在提交说明中。纯维护改动不单独生成发布条目。兼容性改动只描述本版实际改变的行为。更新日志和 GitHub 发布说明中省略“待验证”“待真机确认”等测试进度表述。
- 用户要求提交或推送代码时，若尚未提供本次发布版本号，先向用户询问版本号，等收到答案后再提交或推送。由用户明确指定暂不发版时，才使用 `## Unreleased`。
- 版本号确定后，把本次改动写入对应的 `## <版本号>` 条目。已有该版本条目时合并更新，保留历史版本记录。
- 手动发布前，确认最新 `main` 包含待发布代码和对应日志。日志标题须与 `.github/workflows/release.yml` 中输入的版本号完全一致且不带 `v`，例如输入 `0.6.0beta` 对应 `## 0.6.0beta`。检查该条目有正文，并且 GitHub Release 的说明取自该条目。
- 发布构建、签名和打标签的具体步骤以 `.github/workflows/release.yml` 为准。手动发布使用触发时的 `main` 提交和用户输入的版本号、`versionCode`；如果同名标签指向其他提交，保留现有标签并让发布检查报错，由用户选择新的版本号。

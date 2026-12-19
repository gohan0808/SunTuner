package io.washy.sm8750.tuner

import android.content.Context
import androidx.annotation.StringRes

internal data class LocalizedBackendError(
    @param:StringRes val resId: Int,
    val args: List<String> = emptyList(),
)

private val ExactBackendErrors = mapOf(
    "当前芯片不支持调校" to R.string.backend_err_unsupported_soc,
    "烤机设置恢复失败，请刷新重试" to R.string.backend_err_stress_cleanup,
    "需要 Root 权限" to R.string.backend_err_root_required,
    "管理设备崩溃日志需要 Root 授权" to R.string.backend_err_crash_root_required,
    "有另一个降压或烤机任务正在运行" to R.string.backend_err_task_busy,
    "启动 ID 已改变，请刷新" to R.string.backend_err_boot_id_changed,
    "设备已重启，请重新检测" to R.string.backend_err_device_rebooted,
    "缺少 CPU policy0/policy6 调频接口" to R.string.backend_err_missing_cpufreq,
    "缺少 /sys/bus/scmi_protocol 接口" to R.string.backend_err_missing_scmi_bus,
    "缺少对应内核的 SCMI 电压读表模块" to R.string.backend_err_missing_scmi_module,
    "SCMI 读表模块正在被其他程序使用" to R.string.backend_err_scmi_module_busy,
    "SCMI PERF 读表模块未绑定" to R.string.backend_err_scmi_not_bound,
    "锁频模块参数校验失败" to R.string.backend_err_qos_parameters,
    "当前内核缺少匹配的锁频模块" to R.string.backend_err_missing_qos_module,
    "已有其他任务正在使用锁频模块" to R.string.backend_err_qos_module_busy,
    "未找到 /dev/block/by-name/cdt 分区" to R.string.backend_err_cdt_not_found,
    "未找到 CDT 分区" to R.string.backend_err_cdt_not_found,
    "读取 CDT 分区状态失败" to R.string.backend_err_cdt_status_failed,
    "当前 CDT 与原厂备份不一致，请先还原分区" to R.string.backend_err_cdt_backup_mismatch,
    "当前 CDT 与原厂备份不一致，请先还原分区。" to R.string.backend_err_cdt_backup_mismatch,
    "原厂 CDT 备份无效，已停止写入。" to R.string.backend_err_cdt_backup_invalid,
    "无法确认原厂 CDT 布局，请导出兼容性检测结果。" to R.string.backend_err_cdt_layout_unconfirmed,
    "当前 CDT 分区已开启降压，无需重复构建。" to R.string.backend_err_cdt_already_enabled,
    "当前 CDT 分区已启用 Key 7，无需重复构建。" to R.string.backend_err_cdt_already_enabled,
    "当前 CDT 来自旧版错位布局，请先还原原厂备份。" to R.string.backend_err_cdt_legacy_v6,
    "CDT 镜像无法读取，或与分区大小不一致。" to R.string.backend_err_cdt_restore_size,
    "CDT 镜像损坏或不是原厂格式。" to R.string.backend_err_cdt_restore_invalid,
    "所选原厂镜像与当前 CDT 不匹配。" to R.string.backend_err_cdt_restore_mismatch,
    "无法保存所选备份，或它与已有原厂备份不一致。" to R.string.backend_err_cdt_restore_conflict,
    "无法确认 CDT 已恢复，恢复记录已保留。请勿重启，先刷新重试恢复。" to R.string.backend_err_cdt_rollback_failed,
    "已恢复并校验操作前的完整 CDT" to R.string.backend_err_cdt_rolled_back,
    "写入未开始，CDT 未更改" to R.string.backend_err_cdt_unchanged,
    "CDT 操作失败" to R.string.backend_err_cdt_op_failed,
    "构建 CDT 镜像失败" to R.string.backend_err_cdt_build_failed,
    "CDT 恢复失败" to R.string.backend_err_cdt_recovery_failed,
    "CDT 恢复记录尚未处理，请刷新" to R.string.backend_err_cdt_pending_recovery,
    "仅支持已确认原厂模板的全零 CDT" to R.string.backend_err_cdt_empty_only,
    "当前 CDT 布局或启动状态不满足安全写入条件" to R.string.backend_err_cdt_unsafe_state,
    "未找到原始 CDT 备份，若需移除降压配置恢复出厂请二次确认" to R.string.backend_err_cdt_no_backup,
    "未找到原始 CDT 备份，若需移除 Key 7 恢复出厂请二次确认" to R.string.backend_err_cdt_no_backup,
    "SCMI 电压计划校验失败" to R.string.backend_err_scmi_plan_invalid,
    "系统频点与 SCMI 计划不匹配" to R.string.backend_err_scmi_freq_mismatch,
    "无法确认活动槽位" to R.string.error_unknown_active_slot,
    "活动槽位已变化，请重新检测" to R.string.backend_err_slot_changed,
    "内核未提供可读的 /proc/config.gz" to R.string.backend_err_no_config_gz,
    "需要原厂 CDT 完整备份才能还原" to R.string.error_no_full_backup,
    "无法打开所选 CDT 镜像" to R.string.error_open_selected_cdt,
    "读取 SCMI 计划失败，未开始写入 CDT" to R.string.backend_err_scmi_before_cdt_failed,
    "在线 CPU 状态持续变化，无法读取一致的频点表" to R.string.backend_err_cpu_online_unstable,
    "厂商日志正在使用，请稍后重试" to R.string.backend_err_vendor_log_busy,
    "厂商进程正在使用日志，请稍后重试" to R.string.backend_err_vendor_log_busy,
    "厂商日志正在更新，请刷新后重试" to R.string.backend_err_vendor_log_updating,
    "系统拒绝更新厂商日志" to R.string.backend_err_vendor_log_refused,
    "电源轨参数无效" to R.string.backend_err_cpr_args_invalid,
    "缺少电源轨解析组件" to R.string.backend_err_cpr_tool_missing,
    "未找到可读的 QFPROM 熔丝节点" to R.string.backend_err_qfprom_not_found,
    "未找到可读的 QFPROM12 熔丝节点" to R.string.backend_err_qfprom_not_found,
    "当前 XBL 分区未找到匹配的 CPR 电压表结构" to R.string.backend_err_cpr_table_not_found,
    "当前 vplan 分区未找到匹配的 CPR 电压表结构" to R.string.backend_err_cpr_vplan_table_not_found,
    "未计算出任何有效电源轨电压表" to R.string.backend_err_cpr_empty_result,
)

private val ModuleLoadFailedPattern = Regex("""^加载 (.+) 失败（当前内核 (.+)）$""")
private val ModuleBusyPattern = Regex("""^模块 (.+) 正在被其他程序使用$""")
private val PolicyNoPerfPattern = Regex("""^policy(\d+) 缺少 performance 调速器$""")
private val PolicyGovernorBusyPattern = Regex("""^policy(\d+) 正被其他程序调频$""")
private val PolicyGovernorSwitchPattern = Regex("""^无法切换 policy(\d+) 的调速器$""")
private val PolicyGovernorNotPerfPattern = Regex("""^policy(\d+) 未进入 performance 模式$""")
private val PolicyFreqReadFailedPattern = Regex("""^无法读取 policy(\d+) 频点表$""")
private val PolicyUnsupportedFreqPattern = Regex("""^policy(\d+) 不支持 (\d+) kHz$""")
private val PolicyLayoutMismatchPattern = Regex("""^policy(\d+) 的 CPU 簇布局与 ([0-9+]+) 适配不匹配$""")
private val DeleteRefusedPattern = Regex("""^系统拒绝删除 (.+)$""")
private val XblPartitionMissingPattern = Regex("""^未找到 ((?:xbl|vplan)\S*) 分区$""")
private val QfpromReadFailedPattern = Regex("""^无法读取 QFPROM 熔丝 \((.+)\)$""")
private val XblReadFailedPattern = Regex("""^无法读取 XBL 分区 \((.+)\)$""")

internal fun matchBackendError(line: String): LocalizedBackendError? {
    val trimmed = line.trim()
    ExactBackendErrors[trimmed]?.let { return LocalizedBackendError(it) }
    ModuleLoadFailedPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_module_load_failed, listOf(m.groupValues[1], m.groupValues[2]))
    }
    ModuleBusyPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_module_busy, listOf(m.groupValues[1]))
    }
    PolicyNoPerfPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_policy_no_perf, listOf(m.groupValues[1]))
    }
    PolicyGovernorBusyPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_policy_governor_busy, listOf(m.groupValues[1]))
    }
    PolicyGovernorSwitchPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_policy_governor_switch, listOf(m.groupValues[1]))
    }
    PolicyGovernorNotPerfPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_policy_governor_not_perf, listOf(m.groupValues[1]))
    }
    PolicyFreqReadFailedPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_policy_freq_read_failed, listOf(m.groupValues[1]))
    }
    PolicyUnsupportedFreqPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_policy_unsupported_freq, listOf(m.groupValues[1], m.groupValues[2]))
    }
    PolicyLayoutMismatchPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_policy_layout_mismatch, listOf(m.groupValues[1], m.groupValues[2]))
    }
    DeleteRefusedPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_delete_refused, listOf(m.groupValues[1]))
    }
    XblPartitionMissingPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_xbl_partition_not_found, listOf(m.groupValues[1]))
    }
    QfpromReadFailedPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_qfprom_read_failed, listOf(m.groupValues[1]))
    }
    XblReadFailedPattern.matchEntire(trimmed)?.let { m ->
        return LocalizedBackendError(R.string.backend_err_xbl_read_failed, listOf(m.groupValues[1]))
    }
    return null
}

internal fun Context.localizeBackendErrorLine(line: String): String {
    val matched = matchBackendError(line) ?: return line
    return if (matched.args.isEmpty()) localizedString(matched.resId)
    else localizedString(matched.resId, *matched.args.toTypedArray())
}

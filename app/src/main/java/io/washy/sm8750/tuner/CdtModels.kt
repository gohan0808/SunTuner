package io.washy.sm8750.tuner

import androidx.annotation.StringRes

internal class MissingCdtBackupException(message: String) : IllegalStateException(message)

internal class CdtRecoveryPendingException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

internal enum class CdtOutcome { VERIFIED, UNCHANGED, ROLLED_BACK, UNKNOWN }

internal data class CdtPartition(
    val bootId: String,
    val disk: String,
    val backupStatus: String,
    val standalone: Boolean = false,
    val layoutCanEnable: Boolean = false,
    val pendingReboot: Boolean = false,
    val bootCdt: String = "unknown",
    val xblCdt: String = "unknown",
) {
    val state: PlanState?
        get() = when {
            disk == "legacy_v6" || backupStatus == "mismatch" -> PlanState.CDT_RECOVERY_REQUIRED
            disk == "corrupt" || backupStatus == "invalid" -> PlanState.CORRUPT_CDT
            disk == "slt_enabled" -> PlanState.CDT_WRITTEN
            disk == "empty" || disk == "stock" -> PlanState.STOCK_UNMODIFIED
            else -> null
        }

    val canRestore: Boolean
        get() = disk in setOf("slt_enabled", "legacy_v6") || backupStatus in setOf("match", "enabled_match", "mismatch")

    val canEnableWithoutPlan: Boolean
        get() = standalone && disk in setOf("empty", "stock") && layoutCanEnable && state == PlanState.STOCK_UNMODIFIED
}

internal enum class CdtWriteFailureReason(@param:StringRes val messageRes: Int) {
    BASEBAND_GUARD(R.string.cdt_write_blocked_bbg),
    OPERATION_NOT_PERMITTED(R.string.cdt_write_blocked_eperm),
    READ_ONLY(R.string.cdt_write_blocked_ro),
    PERMISSION_DENIED(R.string.cdt_write_blocked_eacces),
    GENERIC(R.string.cdt_write_blocked_generic),
}

internal data class CdtWriteFailureGuidance(
    val reason: CdtWriteFailureReason,
    val canExportBuiltCdt: Boolean,
    val bootId: String?,
)

internal data class CdtOperationResult(
    val outcome: CdtOutcome,
    val partitionChanged: Boolean,
    val partition: CdtPartition?,
    val plan: DevicePlan?,
    val message: String?,
    val logSaved: Boolean,
    val writeFailure: CdtWriteFailureGuidance? = null,
)

@StringRes
internal fun verifiedCdtReportWarning(partition: CdtPartition?, readVoltagePlan: Boolean, plan: DevicePlan?): Int? =
    when {
        partition == null -> R.string.cdt_verified_status_missing
        readVoltagePlan && !partition.standalone && plan == null -> R.string.cdt_verified_plan_missing
        else -> null
    }

internal enum class CdtImageExportKind { BACKUP, BUILT_ENABLED }

internal data class CdtBackupResult(
    val displayName: String?,
    val sha256: String,
    val kind: CdtImageExportKind = CdtImageExportKind.BACKUP,
)

private val WriteErrnoPattern = Regex("""\berrno=(\d+)\b""")

internal fun analyzeCdtWriteFailure(
    action: String,
    outcome: CdtOutcome,
    output: String,
    partition: CdtPartition?,
): CdtWriteFailureGuidance? {
    if (action != "cdt_enable" && action != "cdt_restore") return null
    if (outcome != CdtOutcome.UNCHANGED && outcome != CdtOutcome.ROLLED_BACK) return null
    val lines = output.lineSequence().toList()
    if (lines.none { it == "CDT_STEP=write_target" }) return null

    val errno = lines.firstOrNull { it.startsWith("CDT_STEP=target_write_error ") }
        ?.let { WriteErrnoPattern.find(it)?.groupValues?.get(1)?.toIntOrNull() }
    val activeLsm = lines.firstOrNull { it.startsWith("CDT_ACTIVE_LSM=") }
        ?.substringAfter('=')
        ?.split(',')
        ?.map(String::trim)
        .orEmpty()
    val hasBasebandGuard = activeLsm.any { it.equals("baseband_guard", ignoreCase = true) }
    val blockdevReadOnly = lines.any { it == "CDT_BLOCKDEV_RO=1" }
    val reason = when {
        hasBasebandGuard -> CdtWriteFailureReason.BASEBAND_GUARD
        errno == 1 -> CdtWriteFailureReason.OPERATION_NOT_PERMITTED
        errno == 30 || blockdevReadOnly -> CdtWriteFailureReason.READ_ONLY
        errno == 13 -> CdtWriteFailureReason.PERMISSION_DENIED
        else -> CdtWriteFailureReason.GENERIC
    }
    val canExportBuiltCdt = action == "cdt_enable" && partition?.state == PlanState.STOCK_UNMODIFIED
    return CdtWriteFailureGuidance(reason, canExportBuiltCdt, partition?.bootId)
}

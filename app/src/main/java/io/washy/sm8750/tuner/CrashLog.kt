package io.washy.sm8750.tuner

import android.content.Context
import androidx.annotation.StringRes
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val CRASH_SOURCE_BOOT_REASON = "系统重启原因"

internal enum class CrashKind(@param:StringRes val labelRes: Int) {
    GPU(R.string.crash_kind_gpu),
    CPU(R.string.crash_kind_cpu),
    DISPLAY(R.string.crash_kind_display),
    WATCHDOG(R.string.crash_kind_watchdog),
    UNKNOWN(R.string.crash_kind_unknown),
}

internal data class CrashEvidence(
    val label: String,
    val text: String,
    val deleteArgs: List<String> = emptyList(),
) {
    fun localizedLabel(bootReasonLabel: String): String =
        if (label == CRASH_SOURCE_BOOT_REASON) bootReasonLabel else label
}

internal data class CrashEntry(
    val id: String,
    val time: Long,
    val kind: CrashKind,
    val source: String,
    val thread: String? = null,
    val frame: String? = null,
    val cpu: Int? = null,
    val detail: String? = null,
    val bootId: String? = null,
    val evidence: List<CrashEvidence> = emptyList(),
)

internal data class CrashScan(
    val bootStartedAt: Long,
    val entries: List<CrashEntry>,
    val kernelEvidence: List<CrashEvidence> = emptyList(),
    val bootId: String? = null,
)

internal const val CRASH_LOG_LIMIT = 40
internal const val KERNEL_LOG_ID_PREFIX = "kernel:"
internal const val BOOT_LOG_ID_PREFIX = "boot:"

private const val MIN_VALID_EPOCH_SEC = 946_684_800L // 2000-01-01T00:00:00Z
private const val STALE_MINIDUMP_SLACK_MS = 60_000L

private val bootIdPattern = Regex("[0-9a-fA-F-]{36}")
private val bootFailure = Regex(
    """(?<!\bno[_ -])(?<![a-z0-9])(?:kernel[_ -]+(?:crash|panic)|watchdog|wdog|minidump)(?![a-z0-9])""",
    RegexOption.IGNORE_CASE,
)
private val explicitNormalBootReason = Regex(
    """^(?:reboot,(?:userrequested|adb|shell|ota|update|recovery|bootloader|fastboot|quiescent|silent|edl)(?:,.*)?|shutdown,(?:userrequested|battery|thermal)(?:,.*)?|cold|powerkey|pwrkey)$""",
    RegexOption.IGNORE_CASE,
)
private val minidumpReason = Regex("""(?<![a-z0-9])minidump(?![a-z0-9])""", RegexOption.IGNORE_CASE)
private val cleanShutdownAction = Regex(
    """^SHUTDOWN_ACTION\s*\|\s*\d+:(?:SYS_RESTART|SYS_POWER_OFF|SYS_HALT)\b""",
)
private val cleanShutdownStage = Regex("""^SHUTDOWN_STAGE_HARDWARE\b""")
private val panicAnchor = Regex(
    """kernel panic|internal error:\s*(?:oops|arm64)|\b(?:hard|soft)\s+lockup\b|(?:watchdog.{0,30}|(?<![a-z0-9])wdog[_\s]+)bite\b""",
    RegexOption.IGNORE_CASE,
)
private val gpuDriver = Regex(
    """\b(?:kgsl|adreno|gmu|mali|kbase|gen\d+_hwsched)(?=[_:\W]|$)""", RegexOption.IGNORE_CASE,
)
private val gpuFault = Regex(
    """\bGPU[\s_]+(?:hang|fault|timeout|page fault|reset failed)\b""", RegexOption.IGNORE_CASE,
)
private val displayDriver = Regex(
    """\b(?:crtc_commit|sde_crtc|sde_encoder|mdss_drm|dpu_crtc|dsi_display)(?=[_:\W]|$)""", RegexOption.IGNORE_CASE,
)
private val cpuFault = Regex(
    """\bmachine check\b|\bCPU\s*[:#]?\s*\d+\b.{0,40}\b(?:stuck|lockup|failed to come online)\b|\b(?:hard|soft) lockup\b.{0,50}\bCPU\s*[:#]?\s*\d+\b""",
    RegexOption.IGNORE_CASE,
)
private val watchdog = Regex("""watchdog|(?<![a-z0-9])wdog(?![a-z0-9])|(?:hard|soft)\s+lockup""", RegexOption.IGNORE_CASE)
private val cpuNumber = Regex("""\bCPU\s*[:#]?\s*(\d{1,3})\b""", RegexOption.IGNORE_CASE)
private val swapperCpu = Regex("""^swapper/(\d{1,3})$""")
private val kernelThread = Regex("""\bComm:\s*(\S+)""")
private val kernelFrame = Regex("""\bpc\s*:\s*([\w.$+-]+(?:/0x[\da-f]+)?)""", RegexOption.IGNORE_CASE)
private val bootDate = Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""")
private val dateFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
private val fileDateFormat = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss")
private val sha256Pattern = Regex("[0-9a-f]{64}")

internal fun CrashEntry.formattedTime(): String =
    dateFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

internal fun CrashEntry.downloadName(): String =
    "SunTuner-Crash-${fileDateFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))}.txt"

internal fun CrashEntry.localizedSource(bootReasonLabel: String): String =
    source.split(" · ").joinToString(" · ") { part ->
        if (part == CRASH_SOURCE_BOOT_REASON) bootReasonLabel else part
    }

internal fun CrashEntry.reportText(context: Context): String = buildString {
    val bootReasonLabel = context.localizedString(R.string.crash_source_boot_reason)
    appendLine(context.localizedString(R.string.crash_report_header))
    appendLine("${formattedTime()} · ${context.localizedString(kind.labelRes)}")
    appendLine(context.localizedString(R.string.crash_report_source, localizedSource(bootReasonLabel)))
    thread?.let { appendLine(context.localizedString(R.string.crash_thread, it)) }
    cpu?.let { appendLine(context.localizedString(R.string.crash_cpu, it)) }
    frame?.let { appendLine(context.localizedString(R.string.crash_frame, it)) }
    detail?.let { appendLine(it) }
    for (record in evidence) {
        appendLine()
        appendLine("=== ${record.localizedLabel(bootReasonLabel)} ===")
        appendLine(record.text)
    }
}
private val kernelTime = Regex("""\[\s*(\d+\.\d+)\]""")

internal fun parseCrashLogs(
    raw: String,
    bootStart: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    bootIdError: String = "Unable to verify system boot ID",
): CrashScan {
    val lines = raw.lineSequence().map { it.replace("\u0000", "").removeSuffix("\r") }.toList()
    val boot = lines.firstOrNull { it.startsWith("CRASH_BOOT ") }?.substringAfter(' ')
        ?.takeIf(bootIdPattern::matches) ?: error(bootIdError)
    val bootMode = lines.firstOrNull { it.startsWith("CRASH_BOOT_MODE ") }?.substringAfter(' ')?.trim()
    val minidumpMtimeSec = lines.firstOrNull { it.startsWith("CRASH_MINIDUMP_MTIME ") }
        ?.substringAfter(' ')?.trim()?.toLongOrNull()
    val propReasonLines = section(lines, "reason").filter(String::isNotBlank)
    val vendorReasonLines = section(lines, "last_boot_reason").filter(String::isNotBlank)
    val cleanShutdown = hasCleanShutdownRecord(section(lines, "shutdown_detect"))
    val propReason = propReasonLines.firstOrNull(bootFailure::containsMatchIn)
    val vendorReasonCandidate = vendorReasonLines.firstOrNull(bootFailure::containsMatchIn)
    val staleMinidump = vendorReasonCandidate != null &&
        minidumpReason.containsMatchIn(vendorReasonCandidate) &&
        minidumpMtimeSec != null &&
        minidumpMtimeSec >= MIN_VALID_EPOCH_SEC &&
        minidumpMtimeSec * 1000L < bootStart - STALE_MINIDUMP_SLACK_MS
    val normalBoot = cleanShutdown ||
        bootMode.equals("reboot", ignoreCase = true) ||
        propReasonLines.any { explicitNormalBootReason.matches(it.trim()) }
    val vendorReasonTrusted = vendorReasonCandidate != null && !normalBoot && !staleMinidump
    val reason = propReason ?: vendorReasonCandidate?.takeIf { vendorReasonTrusted }
    val bootEvidenceLines = if (vendorReasonTrusted) vendorReasonLines + propReasonLines else propReasonLines
    val archive = parseCritical(section(lines, "critical"), zone)
    val kernels = lines.filter { it.startsWith("BEGIN kernel:") }.distinct().mapNotNull { header ->
        val name = header.removePrefix("BEGIN ")
        parseKernel(section(lines, name), name.substringAfter(':'), bootStart)
    }
    val kernel = kernels.maxByOrNull {
        (if (it.kind == CrashKind.UNKNOWN) 0 else 4) +
            (if (it.frame != null) 2 else 0) + (if (it.thread != null) 1 else 0)
    }

    if (reason == null && kernel == null) {
        return CrashScan(bootStart, archive.take(CRASH_LOG_LIMIT), bootId = boot)
    }

    // OPlus archives can be written several minutes after the new boot starts.
    val reportedAt = reason?.let { parseTime(it, zone) }
    val archived = archive.singleOrNull { it.time >= bootStart - 10_000 }
    val current = kernel ?: archived ?: CrashEntry(
        id = "$BOOT_LOG_ID_PREFIX$boot", time = bootStart, kind = kindFor(reason.orEmpty()), source = CRASH_SOURCE_BOOT_REASON,
    )
    val latest = current.copy(
        id = archived?.id ?: current.id,
        time = reportedAt ?: archived?.time ?: bootStart,
        kind = listOfNotNull(current.kind, archived?.kind, kindFor(reason.orEmpty()))
            .firstOrNull { it != CrashKind.UNKNOWN } ?: CrashKind.UNKNOWN,
        source = listOfNotNull(kernel?.source, archived?.source, CRASH_SOURCE_BOOT_REASON.takeIf { reason != null })
            .distinct().joinToString(" · ").ifBlank { current.source },
        thread = current.thread ?: archived?.thread,
        frame = current.frame ?: archived?.frame,
        cpu = current.cpu ?: archived?.cpu,
        detail = current.detail ?: archived?.detail ?: reason?.take(240),
        bootId = boot,
        evidence = (archived?.evidence.orEmpty() +
            kernels.flatMap { it.evidence } +
            listOfNotNull(reason?.let { CrashEvidence(CRASH_SOURCE_BOOT_REASON, bootEvidenceLines.joinToString("\n")) }))
            .distinctBy { it.label },
    )
    val entries = (archive.filterNot { it.id == latest.id } + latest)
        .sortedByDescending { it.time }.take(CRASH_LOG_LIMIT)
    return CrashScan(bootStart, entries, kernels.flatMap { it.evidence }, bootId = boot)
}

private fun hasCleanShutdownRecord(lines: List<String>): Boolean {
    val record = lines.dropWhile { it.trim() != "=== Last shutdown record ===" }
        .drop(1)
        .takeWhile {
            val trimmed = it.trim()
            trimmed != "=== Last shutdown record ===" && !trimmed.startsWith("=== shutdown_detect")
        }
    if (record.isEmpty() || record.any { it.contains("SHUTDOWN_MAGIC_INVALID") }) return false
    val hasNormalAction = record.any { cleanShutdownAction.containsMatchIn(it.trim()) }
    val hasHardwareStage = record.any { cleanShutdownStage.containsMatchIn(it.trim()) }
    return hasNormalAction && hasHardwareStage
}

private fun parseCritical(lines: List<String>, zone: ZoneId): List<CrashEntry> {
    val entries = mutableListOf<CrashEntry>()
    var start = -1
    for ((index, line) in lines.withIndex()) {
        if (line.startsWith("<kernel-panic-begin>")) start = index
        if (!line.startsWith("<kernel-panic-end>") || start < 0) continue
        val block = lines.subList(start, index + 1)
        start = -1
        val date = block.firstOrNull { it.startsWith("log-time:") }?.let { bootDate.find(it)?.value } ?: continue
        val time = parseTime(date, zone) ?: continue
        val marker = block.firstOrNull { it.startsWith("kernel_panic") } ?: continue
        val thread = marker.substringAfter("COMM=", "").substringBefore('|').substringBefore("@,@").nonBlank(90)
        val frame = marker.substringAfter("FST_FRAME=", "").substringBefore('|').substringBefore("@,@").nonBlank(180)
        val detail = marker.substringAfter("KEYINFO=", "").substringBefore("@,@").nonBlank(240)
        val hash = marker.substringAfter("stackhash@:@", "").substringBefore("@,@").nonBlank(64)
        val source = "OPlus critical.log"
        entries += CrashEntry(
            id = "oplus:$time:${hash ?: marker.hashCode()}", time = time,
            kind = kindFor(detail.orEmpty(), thread, frame), source = source,
            thread = thread, frame = frame, cpu = crashCpu(marker, thread), detail = detail,
            evidence = listOf(CrashEvidence(
                source, block.joinToString("\n").take(16_384),
                if (marker.length <= 8192) listOf("delete_critical", date, marker) else emptyList(),
            )),
        )
    }
    return entries.distinctBy { it.id }.sortedByDescending { it.time }
}

private fun parseKernel(lines: List<String>, source: String, time: Long): CrashEntry? {
    val hash = lines.firstOrNull()?.removePrefix("CRASH_HASH ")?.takeIf(sha256Pattern::matches)
    val content = if (lines.firstOrNull()?.startsWith("CRASH_HASH ") == true) lines.drop(1) else lines
    val anchor = content.indexOfLast(panicAnchor::containsMatchIn)
    if (anchor < 0) return null
    val anchorTime = kernelTime.find(content[anchor])?.groupValues?.get(1)?.toDoubleOrNull()
    val context = content.subList(maxOf(0, anchor - 80), minOf(content.size, anchor + 21)).filter { line ->
        val at = kernelTime.find(line)?.groupValues?.get(1)?.toDoubleOrNull()
        anchorTime == null || at == null || at in (anchorTime - 2)..(anchorTime + 1)
    }
    val commLine = context.lastOrNull(kernelThread::containsMatchIn).orEmpty()
    val thread = kernelThread.find(commLine)?.groupValues?.get(1)?.nonBlank(90)
    val frame = context.lastOrNull(kernelFrame::containsMatchIn)
        ?.let { kernelFrame.find(it)?.groupValues?.get(1)?.nonBlank(180) }
    val fault = context.lastOrNull { cpuFault.containsMatchIn(it) }
    val detail = listOfNotNull(fault, content[anchor]).distinct().joinToString("\n")
    // Include the kernel timestamps so the same retained dump keeps its identity across boots.
    val signature = listOfNotNull(commLine, frame, detail).joinToString("\n").hashCode().toUInt().toString(16)
    return CrashEntry(
        id = "$KERNEL_LOG_ID_PREFIX$signature", time = time, kind = kindFor(detail, thread, frame), source = source,
        thread = thread, frame = frame, cpu = crashCpu(fault ?: "$commLine $detail", thread),
        detail = detail.take(320),
        evidence = listOf(CrashEvidence(
            source, content.joinToString("\n").takeLast(98_304),
            if (hash != null) listOf("delete_kernel", source, hash) else emptyList(),
        )),
    )
}

private fun kindFor(detail: String, thread: String? = null, frame: String? = null): CrashKind {
    val location = listOfNotNull(thread, frame).joinToString(" ")
    return when {
        cpuFault.containsMatchIn(detail) -> CrashKind.CPU
        gpuFault.containsMatchIn(detail) || gpuDriver.containsMatchIn(location) -> CrashKind.GPU
        displayDriver.containsMatchIn(location) -> CrashKind.DISPLAY
        gpuDriver.containsMatchIn(detail) && detail.contains("kernel BUG", ignoreCase = true) -> CrashKind.GPU
        watchdog.containsMatchIn(detail) -> CrashKind.WATCHDOG
        else -> CrashKind.UNKNOWN
    }
}

private fun crashCpu(line: String, thread: String?): Int? =
    cpuNumber.find(line)?.groupValues?.get(1)?.toIntOrNull()
        ?: thread?.let { swapperCpu.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }

private fun section(lines: List<String>, name: String): List<String> =
    lines.dropWhile { it != "BEGIN $name" }.drop(1).takeWhile { it != "END $name" }

private fun String.nonBlank(limit: Int): String? = trim().take(limit).takeIf { it.isNotEmpty() }
private fun parseTime(text: String, zone: ZoneId): Long? =
    bootDate.find(text)?.value?.let {
        runCatching { LocalDateTime.parse(it, dateFormat).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
    }

package io.washy.sm8750.tuner

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.system.Os
import android.util.AtomicFile
import android.util.Base64
import androidx.annotation.StringRes
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

internal class LoadControl {
    private var stopRequested = false
    private var stdin: OutputStream? = null

    @Synchronized
    fun attach(stream: OutputStream) {
        stdin = stream
        if (stopRequested) signal()
    }

    @Synchronized
    fun stop() {
        stopRequested = true
        signal()
    }

    @Synchronized
    fun isStopped(): Boolean = stopRequested

    @Synchronized
    fun detach() {
        stdin = null
    }

    private fun signal() {
        val stream = stdin ?: return
        runCatching { stream.write(10); stream.flush() }
        runCatching { stream.close() }
        stdin = null
    }
}

internal class CandidateScmiUnavailable(message: String) : IllegalStateException(message)

internal class CdtCommandTrace(val output: String, val exitCode: Int?, val failure: Exception?) {
    fun field(name: String, delimiter: String = "="): String? =
        output.lineSequence().singleOrNull { it.startsWith("$name$delimiter") }?.substringAfter(delimiter)

    fun hasMarker(marker: String): Boolean = output.lineSequence().any { it == marker }

    fun parsePartition(): CdtPartition {
        failure?.let { throw it }
        return CdtPartition(
            bootId = requireNotNull(field("BOOT", " ")),
            disk = requireNotNull(field("CDT_DISK")),
            backupStatus = requireNotNull(field("CDT_BACKUP_STATUS")),
            standalone = field("CDT_STANDALONE") == "1",
            layoutCanEnable = field("CDT_LAYOUT_CAN_ENABLE") == "1" ||
                field("CDT_EMPTY_CAN_ENABLE") == "1",
            pendingReboot = field("CDT_PENDING_REBOOT") == "1",
            bootCdt = field("BOOT_CDT") ?: "unknown",
            xblCdt = field("XBL_CDT") ?: "unknown",
        )
    }
}

internal class RootBackend(private val context: Context) {
    private val cdtFailureLog = AtomicFile(File(context.filesDir, "cdt-last-failure.txt"))
    val hasCdtFailureLog: Boolean get() = cdtFailureLog.baseFile.isFile
    private val bundle by lazy {
        File(context.filesDir, "backend").also { installAssets("backend", it) }
    }

    private fun str(@StringRes id: Int, vararg args: Any): String = context.localizedString(id, *args)

    private fun installAssets(assetPath: String, directory: File) {
        if (directory.isFile) check(directory.delete()) { str(R.string.error_replace_backend, assetPath) }
        check(directory.isDirectory || directory.mkdirs()) { str(R.string.error_prepare_backend, assetPath) }

        val assets = context.assets
        val names = checkNotNull(assets.list(assetPath)).toSet()
        directory.listFiles()?.forEach { existing ->
            if (existing.name !in names) existing.deleteRecursively()
        }
        for (name in names) {
            val path = "$assetPath/$name"
            val destination = File(directory, name)
            if (!assets.list(path).isNullOrEmpty()) {
                installAssets(path, destination)
                continue
            }
            val temporary = File.createTempFile("tuner-", ".tmp", directory)
            try {
                assets.open(path).use { input ->
                    temporary.outputStream().use { output -> input.copyTo(output) }
                }
                check(temporary.renameTo(destination)) { str(R.string.error_prepare_backend, path) }
            } finally {
                temporary.delete()
            }
        }
    }

    private suspend fun <T> readReport(action: String, parse: (String) -> T): T {
        val output = command(listOf(action))
        return withContext(Dispatchers.Default) { parse(output) }
    }

    suspend fun read(): DevicePlan = readReport("read") { parsePlan(it, context) }

    suspend fun readCprRails(): CprRailOverview = readReport("cpr_rails", VoltagePlanService::parseReport)

    suspend fun readBenchmarkDevice(): BenchmarkDevice =
        readReport("read_frequencies") { parseBenchmarkDevice(it, context) }

    suspend fun readCrashLogs(): String = command(listOf("crash_logs"))

    suspend fun deleteCrashEvidence(args: List<String>) {
        command(listOf("crash_logs") + args)
    }

    suspend fun exportCrashLog(destination: Uri, entry: CrashEntry) = withContext(Dispatchers.IO) {
        val output = context.contentResolver.openOutputStream(destination, "wt")
            ?: error(str(R.string.error_open_save_location))
        output.use { it.write(entry.reportText(context).encodeToByteArray()) }
    }

    suspend fun collectDiagnostics(): CompatibilityReport = withContext(Dispatchers.IO) {
        val installedPackage = context.packageManager.getPackageInfo(context.packageName, 0)
        val apkSha256 = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            File(context.applicationInfo.sourceDir).inputStream().use { input ->
                val buffer = ByteArray(8192)
                var size = input.read(buffer)
                while (size != -1) {
                    digest.update(buffer, 0, size)
                    size = input.read(buffer)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrDefault("unavailable")
        val rootReport = try {
            command(listOf("diagnostics"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val report = buildString {
            appendLine("SunTuner compatibility report v1")
            appendLine("APP_VERSION=${installedPackage.versionName}")
            appendLine("APP_VERSION_CODE=${installedPackage.longVersionCode}")
            appendLine("APK_SHA256=$apkSha256")
            appendLine("MODEL=${Build.MODEL}")
            appendLine("MANUFACTURER=${Build.MANUFACTURER}")
            appendLine("DEVICE=${Build.DEVICE}")
            appendLine("PRODUCT=${Build.PRODUCT}")
            appendLine("BOARD=${Build.BOARD}")
            appendLine("ANDROID_RELEASE=${Build.VERSION.RELEASE}")
            appendLine("FIRMWARE_FINGERPRINT=${Build.FINGERPRINT}")
            appendLine("KERNEL=${Os.uname().release}")
            appendLine("ABIS=${Build.SUPPORTED_ABIS.joinToString(",")}")
            appendLine()
            if (rootReport != null) {
                append(rootReport)
            } else {
                appendLine("ROOT_PROBE=unavailable (check Root authorization and retry)")
            }
            val previousFailure = readCdtFailureLog()
            if (previousFailure != null) {
                appendLine()
                appendLine("[last CDT operation failure]")
                append(previousFailure)
            }
        }
        CompatibilityReport(report, rootReport)
    }

    suspend fun exportDiagnostics(destination: Uri, report: CompatibilityReport) = withContext(Dispatchers.IO) {
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "diagnostics-").toFile()
        try {
            val archive = File(work, "diagnostics.zip")
            val staged = File(work, "entry")
            val slot = report.slotSuffix.orEmpty()
            val bootId = report.bootId
            var missingFiles = 0
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                val inventory = StringBuilder("\n[diagnostic archive]\n")
                val diagnosticFiles = buildList {
                    add("uefi")
                    add("xbl")
                    add("xbl_config")
                    if (report.hasVplanPartitions) {
                        add("vplan")
                        add("vplan_mini")
                    }
                    add("config.gz")
                }
                for (name in diagnosticFiles) {
                    val isFirmware = name != "config.gz"
                    val entryName = if (isFirmware) "$name$slot.img" else name
                    val unavailable = when {
                        bootId == null -> str(R.string.error_no_root_boot_info)
                        isFirmware && slot.isEmpty() -> str(R.string.error_unknown_active_slot)
                        else -> try {
                            readDiagnosticFile(bootId, name, slot, staged)
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            e.message?.lineSequence()?.firstOrNull()?.take(180) ?: str(R.string.error_read_failed)
                        }
                    }
                    if (unavailable == null) {
                        zip.putNextEntry(ZipEntry(entryName))
                        staged.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                        inventory.appendLine("$entryName=collected (${staged.length()} bytes)")
                    } else {
                        missingFiles++
                        inventory.appendLine("$entryName=unavailable ($unavailable)")
                    }
                }
                zip.putNextEntry(ZipEntry("diagnostics.txt"))
                zip.write((report.text + inventory).encodeToByteArray())
                zip.closeEntry()
            }
            val output = context.contentResolver.openOutputStream(destination, "wt")
                ?: error(str(R.string.error_open_compat_archive))
            output.use { stream -> archive.inputStream().use { it.copyTo(stream) } }
            missingFiles
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun readDiagnosticFile(bootId: String, name: String, slot: String, destination: File) =
        withContext(Dispatchers.IO) {
            coroutineContext.ensureActive()
            val process = startRootCommand(listOf("diagnostic_file", bootId, name, slot), destination)
            val cancelHandle = coroutineContext.job.invokeOnCompletion { cause ->
                if (cause != null) process.destroy()
            }
            try {
                process.outputStream.close()
                val report = process.errorStream.bufferedReader().use { it.readText() }
                check(process.waitFor() == 0) {
                    report.lineSequence().firstOrNull { it.startsWith("ERROR ") }?.removePrefix("ERROR ")
                        ?.let { context.localizeBackendErrorLine(it) }
                        ?: str(R.string.error_root_read_failed)
                }
                val size = report.lineSequence().singleOrNull { it.startsWith("SIZE ") }
                    ?.removePrefix("SIZE ")?.toLongOrNull()
                check(size != null && size > 0 && destination.length() == size) { str(R.string.error_incomplete_file) }
            } finally {
                cancelHandle.dispose()
                process.destroy()
            }
        }

    suspend fun enableCdt(bootId: String, readVoltagePlan: Boolean = true): CdtOperationResult =
        cdtCommand(listOf("cdt_enable", bootId), readVoltagePlan)

    suspend fun restoreCdt(
        bootId: String,
        fallbackClean: Boolean,
        source: Uri?,
        readVoltagePlan: Boolean = true,
    ): CdtOperationResult =
        withContext(Dispatchers.IO) {
            val args = listOf("cdt_restore", bootId)
            if (source == null) {
                return@withContext cdtCommand(
                    if (fallbackClean) args + "--fallback-clean" else args,
                    readVoltagePlan,
                )
            }

            val staged = File.createTempFile("cdt-restore-", ".img", context.cacheDir)
            try {
                val sourceStream = context.contentResolver.openInputStream(source)
                    ?: error(str(R.string.error_open_selected_cdt))
                sourceStream.use { input ->
                    staged.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            total += count
                            check(total <= 1_048_576) { str(R.string.error_cdt_file_too_large) }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                cdtCommand(args + listOf("--from-file", staged.path), readVoltagePlan)
            } finally {
                staged.delete()
            }
        }

    suspend fun readCdtPartition(): CdtPartition =
        traceCommand(listOf("cdt_status"), StringBuilder()).parsePartition()

    suspend fun retryCdtRecovery(appendFailureLog: Boolean) = withContext(NonCancellable + Dispatchers.IO) {
        val log = StringBuilder()
        val recovery = traceCommand(listOf("cdt_recover"), log)
        val recoveryStarted = recovery.hasMarker("CDT_RECOVERY_BEGIN")
        if (appendFailureLog || recoveryStarted) {
            saveCdtFailureLog(readCdtFailureLog().orEmpty() + log)
        }
        recovery.failure?.let { err ->
            if (recoveryStarted) {
                throw CdtRecoveryPendingException(err.message ?: str(R.string.backend_err_cdt_recovery_failed), err)
            }
            throw err
        }
        recovery.field("CDT_RECOVERY")
    }

    private suspend fun cdtCommand(args: List<String>, readVoltagePlan: Boolean): CdtOperationResult =
        withContext(NonCancellable + Dispatchers.IO) {
        val log = StringBuilder()
        log.appendLine("SunTuner CDT operation log v2")
        log.appendLine("START_UTC=${Instant.now()}")
        log.appendLine("MODEL=${Build.MODEL}")
        log.appendLine("FIRMWARE_FINGERPRINT=${Build.FINGERPRINT}")
        log.appendLine("KERNEL=${Os.uname().release}")
        log.appendLine("APP_VERSION=${context.packageManager.getPackageInfo(context.packageName, 0).versionName}")
        val operation = traceCommand(args, log)
        val operationFailure = operation.failure
        if (operationFailure is MissingCdtBackupException) throw operationFailure
        val started = operation.hasMarker("CDT_OPERATION_BEGIN")
        var outcome = when (operation.field("CDT_RESULT")) {
            "verified" -> CdtOutcome.VERIFIED
            "unchanged" -> CdtOutcome.UNCHANGED
            "rolled_back" -> CdtOutcome.ROLLED_BACK
            else -> if (operation.exitCode == 1 && !started && !operation.hasMarker("CDT_RECOVERY_BEGIN")) {
                CdtOutcome.UNCHANGED
            } else {
                CdtOutcome.UNKNOWN
            }
        }
        if (outcome != CdtOutcome.VERIFIED || operationFailure != null) {
            saveCdtFailureLog(log.toString())
        }
        var partitionChanged = operation.field("CDT_ACTION") in
            setOf("enabled_verified", "restored_from_backup", "restored_clean_fallback")
        if (outcome == CdtOutcome.UNKNOWN) {
            val recovery = traceCommand(listOf("cdt_recover", args[1]), log)
            if (started && recovery.failure == null) {
                outcome = when (recovery.field("CDT_RECOVERY")) {
                    "target_verified" -> CdtOutcome.VERIFIED
                    "previous_verified" -> CdtOutcome.ROLLED_BACK
                    else -> CdtOutcome.UNKNOWN
                }
                partitionChanged = outcome == CdtOutcome.VERIFIED
            }
        }

        val partition = if (outcome == CdtOutcome.UNKNOWN) null else reportOrNull(log) {
            traceCommand(listOf("cdt_status"), log).parsePartition()
        }
        val shouldReadPlan = readVoltagePlan && partition != null && !partition.standalone
        val plan = if (!shouldReadPlan) null else reportOrNull(log) {
            val report = traceCommand(listOf("read"), log)
            report.failure?.let { throw it }
            parsePlan(report.output, context)
        }
        val reportWarning = verifiedCdtReportWarning(partition, readVoltagePlan, plan)
        val writeFailure = analyzeCdtWriteFailure(args.firstOrNull().orEmpty(), outcome, operation.output, partition)
        val message = when {
            writeFailure != null && writeFailure.canExportBuiltCdt ->
                str(R.string.cdt_write_failed_banner_export, str(writeFailure.reason.messageRes))
            writeFailure != null ->
                str(R.string.cdt_write_failed_banner_retry, str(writeFailure.reason.messageRes))
            outcome == CdtOutcome.VERIFIED -> reportWarning?.let { str(it) }
            outcome == CdtOutcome.UNCHANGED ->
                str(R.string.cdt_unchanged_with_detail, operationFailure?.message ?: str(R.string.cdt_write_not_started))
            outcome == CdtOutcome.ROLLED_BACK -> str(R.string.cdt_rolled_back)
            else -> str(R.string.cdt_unknown_outcome)
        }
        log.appendLine("FINAL_CDT_RESULT=$outcome")
        log.appendLine("END_UTC=${Instant.now()}")
        val logSaved = (outcome != CdtOutcome.VERIFIED || operationFailure != null || reportWarning != null) &&
            saveCdtFailureLog(log.toString())
        CdtOperationResult(outcome, partitionChanged, partition, plan, message, logSaved, writeFailure)
    }

    private suspend fun traceCommand(args: List<String>, log: StringBuilder): CdtCommandTrace {
        val output = StringBuilder()
        var exitCode: Int? = null
        log.appendLine()
        log.appendLine("[${Instant.now()}] ${args.joinToString(" ")}")
        val failure = try {
            command(args, onLine = {
                output.appendLine(it)
                log.appendLine(it)
            }, onExit = {
                exitCode = it
                log.appendLine("ROOT_EXIT=$it")
            })
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.appendLine(e.stackTraceToString())
            e
        }
        return CdtCommandTrace(output.toString(), exitCode, failure)
    }

    private inline fun <T> reportOrNull(log: StringBuilder, read: () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.appendLine("REPORT_ERROR=${e.message}")
        null
    }

    private fun saveCdtFailureLog(log: String): Boolean = runCatching {
        val stream = cdtFailureLog.startWrite()
        try {
            stream.write(log.toByteArray(Charsets.UTF_8))
            cdtFailureLog.finishWrite(stream)
        } catch (e: Exception) {
            cdtFailureLog.failWrite(stream)
            throw e
        }
    }.isSuccess

    private fun readCdtFailureLog(): String? = runCatching {
        cdtFailureLog.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrNull()

    suspend fun exportCdtFailureLog(destination: Uri) = withContext(Dispatchers.IO) {
        val log = readCdtFailureLog() ?: error(str(R.string.error_no_saved_cdt_log))
        val output = context.contentResolver.openOutputStream(destination, "wt")
            ?: error(str(R.string.error_open_cdt_log))
        output.bufferedWriter(Charsets.UTF_8).use { it.write(log) }
    }

    suspend fun reboot(bootId: String) {
        command(listOf("reboot", bootId))
    }

    suspend fun backupCdt(destination: Uri): CdtBackupResult =
        exportCdtImage(listOf("cdt_backup"), destination, CdtImageExportKind.BACKUP, R.string.error_open_cdt_backup)

    suspend fun exportBuiltCdt(bootId: String, destination: Uri): CdtBackupResult =
        exportCdtImage(listOf("cdt_export_enabled", bootId), destination, CdtImageExportKind.BUILT_ENABLED, R.string.error_open_cdt_image)

    private suspend fun exportCdtImage(
        args: List<String>,
        destination: Uri,
        kind: CdtImageExportKind,
        @StringRes openErrorRes: Int,
    ): CdtBackupResult = withContext(Dispatchers.IO) {
        val output = command(args)
        val sha256 = output.lineSequence().singleOrNull { it.startsWith("CDT_SHA256 ") }
            ?.removePrefix("CDT_SHA256 ")
            ?: error(str(R.string.error_missing_image_hash))
        val encoded = output.substringAfter("CDT_IMAGE_BEGIN\n", "").substringBefore("\nCDT_IMAGE_END", "")
        check(encoded.isNotBlank()) { str(R.string.error_missing_cdt_image) }
        val image = Base64.decode(encoded, Base64.DEFAULT)
        val actualSha256 = MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it) }
        check(actualSha256 == sha256) { str(R.string.error_cdt_hash_mismatch) }

        val resolver = context.contentResolver
        val stream = resolver.openOutputStream(destination, "wt") ?: error(str(openErrorRes))
        stream.use { it.write(image) }
        val displayName = runCatching {
            resolver.query(destination, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        CdtBackupResult(displayName, sha256, kind)
    }

    suspend fun runLoad(
        device: BenchmarkDevice,
        config: LoadConfig,
        control: LoadControl,
        allowExtraFrequencies: Boolean,
        onLine: (String) -> Unit,
    ): LoadStats? {
        val targetArg = if (config.mode == FrequencyMode.FIXED && config.targets.isNotEmpty()) {
            "targets=" + config.targets.entries.sortedBy { it.key }.joinToString(",") { (domain, khz) -> "$domain:$khz" }
        } else {
            "targets=-"
        }
        val args = listOf(
            "load", device.bootId, config.mask.toString(), config.threads.toString(), config.seconds.toString(),
            config.mode.argument, targetArg, config.workload.argument,
        )
        val output = command(args, control, onLine)
        return withContext(Dispatchers.Default) {
            parseLoadStats(output, config, device.frequencies, allowExtraFrequencies, context)
        }
    }

    private suspend fun command(
        args: List<String>,
        control: LoadControl? = null,
        onLine: (String) -> Unit = {},
        onExit: (Int) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val process = startRootCommand(args)
        val cancelHandle = coroutineContext.job.invokeOnCompletion { cause ->
            if (cause != null) {
                control?.stop()
                process.destroy()
            }
        }
        try {
            if (control == null) process.outputStream.close() else control.attach(process.outputStream)
            val output = process.inputStream.bufferedReader().use { reader ->
                buildString {
                    reader.forEachLine {
                        appendLine(it)
                        onLine(it)
                    }
                }
            }
            val exitCode = process.waitFor()
            onExit(exitCode)
            if (exitCode != 0) {
                val rawErrors = output.lineSequence().filter { it.startsWith("ERROR ") }
                    .map { it.removePrefix("ERROR ") }.toList()
                val backupMissing = rawErrors.firstOrNull { it.startsWith("CDT_NO_BACKUP ") }
                if (backupMissing != null) {
                    throw MissingCdtBackupException(
                        context.localizeBackendErrorLine(backupMissing.removePrefix("CDT_NO_BACKUP ")),
                    )
                }
                val errors = rawErrors.map { context.localizeBackendErrorLine(it) }
                val message = errors.joinToString("\n").ifBlank {
                    output.trim().takeLast(500).ifBlank { str(R.string.error_root_cmd_failed) }
                }
                if (exitCode == 42 && args == listOf("read") && rawErrors.size == 1) {
                    throw CandidateScmiUnavailable(message)
                }
                error(message)
            }
            output
        } finally {
            cancelHandle.dispose()
            control?.detach()
            runCatching { process.outputStream.close() }
            if (process.isAlive) process.destroy()
        }
    }

    private fun startRootCommand(args: List<String>, output: File? = null): Process {
        val command = listOf("/system/bin/sh", File(bundle, "controller.sh").path, bundle.path) + args
        val builder = ProcessBuilder("su", "-c", command.joinToString(" ") { shellQuote(it) })
        if (output == null) builder.redirectErrorStream(true) else builder.redirectOutput(output)
        return try {
            builder.start()
        } catch (e: java.io.IOException) {
            throw IllegalStateException(str(R.string.error_start_root_backend), e)
        }
    }

    private fun shellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"
}

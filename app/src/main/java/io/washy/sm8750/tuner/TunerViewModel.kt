package io.washy.sm8750.tuner

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class TunerViewModel(app: Application) : AndroidViewModel(app) {
    private val backend = RootBackend(app)
    private val platform = PlatformProfile.currentDevice()
    private val usesSysfsFrequencies = platform.usesSysfsFrequencies
    private val crashLogStore = CrashLogStore(app)
    private val _crashLogState = MutableStateFlow(CrashLogState())
    val crashLogState = _crashLogState.asStateFlow()
    private val _cprRailState = MutableStateFlow(CprRailUiState())
    val cprRailState = _cprRailState.asStateFlow()
    private val thermal = app.getSystemService(PowerManager::class.java)
    private val _state = MutableStateFlow(
        ScreenState(
            defaultTopology = platform.defaultTopology,
            hasCdtFailureLog = backend.hasCdtFailureLog,
        ),
    )
    val state = _state.asStateFlow()
    private var control: LoadControl? = null

    private fun str(@StringRes id: Int, vararg args: Any): String =
        getApplication<Application>().localizedString(id, *args)

    init {
        // The legacy refresh loads PJZ110-specific probe modules.
        if (usesSysfsFrequencies || Build.MODEL.equals("PJZ110", ignoreCase = true)) refresh()
    }

    fun refreshCprRails() {
        if (!platform.supportsCprRails || _cprRailState.value.loading) return
        _cprRailState.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val overview = backend.readCprRails()
                _cprRailState.update { it.copy(overview = overview, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cprRailState.update {
                    it.refreshFailed(e.message?.take(220) ?: str(R.string.error_operation_failed))
                }
            } finally {
                _cprRailState.update { it.copy(loading = false) }
            }
        }
    }

    fun refreshCrashLogs() = updateCrashLogs(R.string.crash_err_refresh) {
        val history = withContext(Dispatchers.IO) { crashLogStore.read() }
        _crashLogState.update { it.copy(entries = history.entries) }
        val scan = scanCrashLogs()
        withContext(Dispatchers.IO) {
            val updated = history.withScan(scan)
            if (updated != history) crashLogStore.write(updated)
            _crashLogState.update { it.copy(entries = updated.entries) }
        }
    }

    fun deleteCrashLogs(entryId: String?) = updateCrashLogs(R.string.crash_err_delete) {
        val history = withContext(Dispatchers.IO) { crashLogStore.read() }
        val scan = scanCrashLogs()
        val current = history.withScan(scan)
        val selected = current.entries.filter { entryId == null || it.id == entryId }
        if (entryId != null) check(selected.isNotEmpty()) { str(R.string.crash_err_changed) }

        val clearAll = entryId == null
        val archive = listOf("delete_critical")
        fun commandFor(record: CrashEvidence): List<String>? = when {
            record.deleteArgs.isEmpty() -> null
            clearAll && record.deleteArgs.first() == archive.first() -> archive
            else -> record.deleteArgs
        }
        val evidence = selected.flatMap { it.evidence } + if (clearAll) scan.kernelEvidence else emptyList()
        val commands = (listOfNotNull(archive.takeIf { clearAll }) + evidence.mapNotNull(::commandFor)).distinct()
        val failures = mutableMapOf<List<String>, String>()
        for (command in commands) {
            try {
                backend.deleteCrashEvidence(command)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures[command] = e.message?.take(180) ?: str(R.string.crash_err_device_refused)
            }
        }

        val failedEntries = selected.mapNotNull { entry ->
            val retainedEvidence = entry.evidence.filter { commandFor(it) in failures }
            when {
                retainedEvidence.isNotEmpty() -> entry.copy(evidence = retainedEvidence)
                archive in failures && entry.evidence.isEmpty() && entry.source.contains("OPlus critical.log") -> entry
                else -> null
            }
        }
        val remaining = current.copy(entries = (current.entries - selected.toSet()) + failedEntries)
        withContext(Dispatchers.IO) { crashLogStore.write(remaining) }
        _crashLogState.update { it.copy(entries = remaining.entries) }

        val after = scanCrashLogs()
        val updated = remaining.withScan(after)
        withContext(Dispatchers.IO) { crashLogStore.write(updated) }
        val observed = if (clearAll) after.entries else after.entries.filter { it.id == entryId }
        val stillPresent = observed.flatMap { it.evidence }.mapNotNull(::commandFor)
            .any { it in commands && it !in failures }
        val failureDetails = failures.values.distinct().joinToString("\n")
        val readOnly = evidence.any { it.deleteArgs.isEmpty() }
        _crashLogState.update {
            when {
                failures.isNotEmpty() -> it.copy(error = str(R.string.crash_err_partial_delete, failureDetails))
                stillPresent -> it.copy(error = str(R.string.crash_err_still_present))
                readOnly -> it.copy(notice = str(R.string.crash_notice_readonly_remaining))
                else -> it.copy(notice = str(R.string.crash_notice_deleted))
            }
        }
        _crashLogState.update { it.copy(entries = updated.entries) }
    }

    fun exportCrashLog(destination: Uri, entry: CrashEntry) {
        updateCrashLogs(R.string.crash_err_export) {
            backend.exportCrashLog(destination, entry)
            _crashLogState.update { it.copy(notice = str(R.string.crash_notice_exported)) }
        }
    }

    private suspend fun scanCrashLogs(): CrashScan {
        val raw = backend.readCrashLogs()
        val bootStart = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val bootIdError = str(R.string.crash_err_boot_id)
        return withContext(Dispatchers.IO) { parseCrashLogs(raw, bootStart, bootIdError = bootIdError) }
    }

    private fun updateCrashLogs(@StringRes errorLabelRes: Int, action: suspend () -> Unit) {
        if (_crashLogState.value.busy) return
        _crashLogState.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _crashLogState.update {
                    it.copy(error = listOfNotNull(str(errorLabelRes), e.message?.take(180)).joinToString("\n"))
                }
            } finally {
                _crashLogState.update { it.copy(busy = false) }
            }
        }
    }

    fun refresh() {
        if (!platform.supported) {
            _state.update { it.copy(error = str(R.string.backend_err_unsupported_soc)) }
            return
        }
        launchOperation(Operation.READING, str(R.string.status_reading)) {
            refreshCprRails()
            refreshDevicePlan()
        }
    }

    private suspend fun refreshDevicePlan() {
        val wasUncertain = _state.value.cdtUncertain
        val recovery = try {
            val recovered = backend.retryCdtRecovery(appendFailureLog = wasUncertain)
            val partition = backend.readCdtPartition()
            _state.update {
                it.copy(cdtPartition = partition, cdtUncertain = false, hasCdtFailureLog = backend.hasCdtFailureLog)
            }
            Result.success(when (recovered) {
                "previous_verified" -> str(R.string.cdt_recovered_previous)
                "target_verified" -> str(R.string.cdt_recovered_target)
                else -> null
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: CdtRecoveryPendingException) {
            _state.update {
                it.copy(cdtPartition = null, cdtUncertain = true, hasCdtFailureLog = backend.hasCdtFailureLog)
            }
            Result.failure(e)
        } catch (e: Exception) {
            _state.update { it.copy(cdtPartition = null, hasCdtFailureLog = backend.hasCdtFailureLog) }
            Result.failure(e)
        }
        val cpu = if (usesSysfsFrequencies) {
            val device = try {
                backend.readBenchmarkDevice()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(benchmarkDevice = null) }
                recovery.getOrThrow()
                throw e
            }
            _state.update {
                it.copy(
                    benchmarkDevice = device,
                    cores = it.cores.intersect(device.online).ifEmpty { setOfNotNull(device.online.firstOrNull()) },
                    frequencyMode = if (!device.canAttemptFixed && it.frequencyMode == FrequencyMode.FIXED) {
                        FrequencyMode.SYSTEM
                    } else it.frequencyMode,
                    lastRun = it.lastRun.takeIf { _ -> device.sameCpuConfiguration(it.benchmarkDevice) },
                )
            }
            device
        } else null
        val recoveryMessage = recovery.getOrThrow()
        if (cpu?.voltageModule == ModuleAvailability.UNAVAILABLE) {
            _state.update {
                it.copy(plan = null, error = recoveryMessage)
            }
            return
        }
        try {
            val plan = backend.read()
            if (cpu != null) {
                require(plan.bootId == cpu.bootId) { str(R.string.error_boot_id_changed_plan) }
            }
            updatePlan(plan)
            if (recoveryMessage != null) _state.update { it.copy(error = recoveryMessage) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(benchmarkDevice = cpu?.afterVoltageRead(success = false)) }
            if (recoveryMessage == null) throw e
            throw IllegalStateException(str(R.string.cdt_recovered_plan_failed, recoveryMessage), e)
        }
    }

    fun checkCompatibility() = launchOperation(Operation.EXPORTING_DIAGNOSTICS, str(R.string.status_checking_compat)) {
        val report = backend.collectDiagnostics()
        _state.update { it.copy(compatibilityReport = report, diagnosticMissingFiles = null) }
    }

    fun exportDiagnostics(destination: Uri) {
        val report = _state.value.compatibilityReport ?: return
        launchOperation(Operation.EXPORTING_DIAGNOSTICS, str(R.string.status_saving_compat)) {
            _state.update { it.copy(diagnosticMissingFiles = null) }
            val missingFiles = backend.exportDiagnostics(destination, report)
            _state.update { it.copy(diagnosticMissingFiles = missingFiles) }
        }
    }

    fun dismissDiagnosticsResult() = _state.update {
        if (it.operation != null) it else it.copy(compatibilityReport = null, diagnosticMissingFiles = null, error = null)
    }

    fun exportCdtFailureLog(destination: Uri) =
        launchOperation(Operation.EXPORTING_DIAGNOSTICS, str(R.string.status_exporting_cdt_log)) {
            backend.exportCdtFailureLog(destination)
            _state.update { it.copy(cdtLogExportComplete = true) }
        }

    fun dismissCdtLogExportResult() = _state.update { it.copy(cdtLogExportComplete = false) }

    fun backupCdt(destination: Uri) {
        val current = _state.value
        if (current.cdtUncertain || (current.cdtPartition == null && current.plan == null)) return
        launchOperation(Operation.BACKUP_CDT, str(R.string.status_backing_up_cdt)) {
            val result = backend.backupCdt(destination)
            _state.update { it.copy(cdtBackupResult = result) }
        }
    }

    fun dismissCdtBackupResult() = _state.update { it.copy(cdtBackupResult = null) }

    fun dismissCdtWriteFailurePrompt() = _state.update { it.copy(cdtWriteFailurePrompt = null) }

    fun exportBuiltCdt(destination: Uri) {
        val bootId = _state.value.cdtBuiltExportBootId ?: _state.value.cdtEnableBootId ?: return
        launchOperation(Operation.EXPORTING_CDT, str(R.string.status_building_cdt)) {
            val result = backend.exportBuiltCdt(bootId, destination)
            _state.update { it.copy(cdtBackupResult = result, cdtWriteFailurePrompt = null) }
        }
    }

    fun enableCdt() {
        val current = _state.value
        val bootId = current.cdtEnableBootId ?: return
        val readPlan = current.benchmarkDevice?.voltagePlanSupported != false && current.cdtPartition?.standalone != true
        launchOperation(Operation.WRITING_CDT, str(R.string.status_enabling_cdt)) {
            applyCdtResult(backend.enableCdt(bootId, readVoltagePlan = readPlan), RebootPrompt.ENABLED_CDT)
        }
    }

    fun restoreCdt(fallbackClean: Boolean = false, source: Uri? = null) {
        val state = _state.value
        if (state.cdtUncertain) return
        val plan = state.plan
        val partition = state.cdtPartition
        val bootId = partition?.bootId ?: plan?.bootId ?: return
        if (source == null && partition?.canRestore != true && plan?.cdtDisk != "slt_enabled" &&
            plan?.hasCdtBackup != true && plan?.state != PlanState.EXTERNAL_RUNTIME) return
        val readPlan = state.benchmarkDevice?.voltagePlanSupported != false && partition?.standalone != true
        _state.update { it.copy(pendingRestoreNoBackup = false) }
        launchOperation(Operation.WRITING_CDT, str(R.string.status_restoring_cdt)) {
            try {
                applyCdtResult(
                    backend.restoreCdt(bootId, fallbackClean, source, readVoltagePlan = readPlan),
                    RebootPrompt.RESTORED_CDT,
                )
            } catch (e: MissingCdtBackupException) {
                if (usesSysfsFrequencies) throw IllegalStateException(str(R.string.error_no_full_backup), e)
                _state.update { it.copy(pendingRestoreNoBackup = true) }
            }
        }
    }

    private fun applyCdtResult(result: CdtOperationResult, success: RebootPrompt) {
        result.plan?.let(::updatePlan)
        val exportableFailure = result.writeFailure?.takeIf { it.canExportBuiltCdt && it.bootId != null }
        _state.update {
            it.copy(
                plan = result.plan,
                cdtPartition = result.partition,
                cdtUncertain = result.outcome == CdtOutcome.UNKNOWN,
                error = result.message,
                cdtFailureFeedback = result.message != null && result.logSaved,
                cdtWriteFailurePrompt = exportableFailure,
                cdtBuiltExportBootId = exportableFailure?.bootId,
                hasCdtFailureLog = backend.hasCdtFailureLog,
                rebootPrompt = success.takeIf {
                    result.outcome == CdtOutcome.VERIFIED && result.partitionChanged &&
                        (result.partition != null || result.plan != null)
                },
            )
        }
    }

    fun dismissRestoreNoBackup() = _state.update { it.copy(pendingRestoreNoBackup = false) }

    fun dismissRebootPrompt() = _state.update { it.copy(rebootPrompt = null) }

    fun rebootNow() {
        val state = _state.value
        if (state.cdtUncertain) return
        val bootId = state.cdtPartition?.bootId ?: state.plan?.bootId ?: return
        _state.update { it.copy(rebootPrompt = null) }
        launchOperation(Operation.REBOOTING, str(R.string.status_rebooting)) {
            backend.reboot(bootId)
        }
    }

    fun applyPreset(cores: Set<Int>) = _state.update { state ->
        if (state.operation != null) return@update state
        val available = cores.intersect(state.benchmarkOnline)
        if (available.isEmpty()) return@update state
        state.copy(cores = available, threads = available.size.toString())
    }

    fun toggleCore(core: Int) = _state.update { state ->
        if (state.operation != null || core !in state.benchmarkOnline) return@update state
        val selected = if (core in state.cores) state.cores - core else state.cores + core
        val threads = state.threads.toIntOrNull()
        state.copy(
            cores = selected,
            threads = if (threads != null && threads < selected.size) selected.size.toString() else state.threads,
        )
    }

    fun setThreads(input: String) {
        if (input.length <= 2 && input.all { it in '0'..'9' }) {
            _state.update { if (it.operation == null) it.copy(threads = input) else it }
        }
    }

    fun setDuration(seconds: Int) = _state.update {
        if (it.operation == null && seconds in BENCHMARK_DURATIONS_SECONDS) {
            it.copy(durationSeconds = seconds)
        } else it
    }

    fun setFrequencyMode(mode: FrequencyMode) = _state.update {
        if (it.operation == null) it.copy(frequencyMode = mode) else it
    }

    fun setWorkload(kind: WorkloadKind) = _state.update {
        if (it.operation == null) it.copy(workload = kind) else it
    }

    fun setFixedFrequency(domain: Int, khz: Int) = _state.update {
        if (it.operation == null) it.copy(fixedFrequencies = it.fixedFrequencies + (domain to khz)) else it
    }

    fun startLoad() {
        val snapshot = _state.value
        val config = snapshot.config ?: return
        if (!snapshot.benchmarkOnline.containsAll(config.cores)) return
        val plan = snapshot.plan
        val cpu = snapshot.benchmarkDevice ?: plan?.let {
            BenchmarkDevice(
                bootId = it.bootId,
                online = it.online,
                frequencies = it.current.frequenciesByDomain(),
                fixedModule = ModuleAvailability.AVAILABLE,
                topology = it.topology,
            )
        } ?: return

        suspend fun verifyInputs(plan: DevicePlan?) {
            if (snapshot.benchmarkDevice != null) {
                val current = backend.readBenchmarkDevice()
                val activeDomains = config.activeDomains
                check(
                    current.bootId == cpu.bootId &&
                        current.topology == cpu.topology &&
                        current.online.containsAll(config.cores) &&
                        activeDomains.all { current.frequencies[it] == cpu.frequencies[it] } &&
                        (config.mode != FrequencyMode.FIXED || current.fixedModule == cpu.fixedModule),
                ) { str(R.string.error_device_state_changed) }
            }
            if (plan != null && !platform.skipPreLoadPlanReRead) {
                val current = backend.read()
                updatePlan(current)
                check(current.bootId == cpu.bootId && current.bootId == plan.bootId &&
                    current.state == plan.state && current.current == plan.current &&
                    current.online.containsAll(config.cores)) { str(R.string.error_plan_state_changed) }
            }
        }

        launchOperation(Operation.LOADING, str(R.string.status_preparing_load)) {
            val session = LoadControl()
            control = session
            try {
                val run = runVerifiedLoad(
                    config, plan, ::verifyInputs,
                    onUnavailable = { failure ->
                        _state.update {
                            it.copy(
                                plan = null,
                                benchmarkDevice = it.benchmarkDevice?.copy(voltageModule = ModuleAvailability.UNAVAILABLE),
                                error = failure.message,
                            )
                        }
                    },
                    thermalStatus = { thermal?.currentThermalStatus },
                ) {
                    if (session.isStopped()) return@runVerifiedLoad null
                    runTimedLoad(cpu, config, session, allowExtraFrequencies = snapshot.benchmarkDevice != null)
                } ?: return@launchOperation
                _state.update { it.copy(lastRun = run) }
            } finally {
                control = null
            }
        }
    }

    private suspend fun runTimedLoad(
        device: BenchmarkDevice,
        config: LoadConfig,
        session: LoadControl,
        allowExtraFrequencies: Boolean,
    ): LoadStats? {
        var firstPolicy: String? = null
        var ticks = 0
        return backend.runLoad(device, config, session, allowExtraFrequencies) { line ->
            if (line == "QOS_CANDIDATE_FAILED") {
                _state.update { it.rejectFixedCandidate() }
            } else if (line.startsWith("PROGRESS ")) {
                val policy = line.substringAfter(' ').substringBefore(' ')
                // The worker emits one line per active policy each second.
                if (firstPolicy == null) firstPolicy = policy
                if (policy == firstPolicy) {
                    ticks = (ticks + 1).coerceAtMost(config.seconds)
                    _state.update { it.copy(loadPhaseElapsedSec = ticks) }
                }
            }
        }
    }

    fun stopLoad() {
        val session = control ?: return
        if (_state.value.loadStopping) return
        _state.update { it.copy(loadStopping = true) }
        viewModelScope.launch(Dispatchers.IO) { session.stop() }
    }

    override fun onCleared() {
        val active = control ?: return
        Thread { active.stop() }.start()
    }

    private fun updatePlan(plan: DevicePlan) = _state.update {
        val sameBoot = it.plan?.bootId == plan.bootId
        val cores = it.cores.intersect(plan.online)
        it.copy(
            plan = plan,
            benchmarkDevice = it.benchmarkDevice?.afterVoltageRead(success = true),
            cores = cores.ifEmpty { setOfNotNull(plan.online.firstOrNull()) },
            lastRun = it.lastRun.takeIf { run -> sameBoot && run?.plan == plan.current },
        )
    }

    private fun launchOperation(operation: Operation, status: String, block: suspend () -> Unit) {
        if (_state.value.operation != null) return
        _state.update {
            it.copy(
                operation = operation,
                status = status,
                loadPhaseElapsedSec = 0,
                error = null,
                cdtFailureFeedback = false,
                cdtWriteFailurePrompt = null,
                cdtBuiltExportBootId = if (operation == Operation.READING || operation == Operation.WRITING_CDT) {
                    null
                } else it.cdtBuiltExportBootId,
                hasCdtFailureLog = backend.hasCdtFailureLog,
                rebootPrompt = if (operation == Operation.WRITING_CDT) null else it.rebootPrompt,
            )
        }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (operation == Operation.READING) _state.update { it.copy(plan = null) }
                _state.update {
                    it.copy(
                        error = e.message ?: str(R.string.error_operation_failed),
                        cdtFailureFeedback = operation == Operation.READING && backend.hasCdtFailureLog,
                        hasCdtFailureLog = backend.hasCdtFailureLog,
                    )
                }
            } finally {
                _state.update {
                    it.copy(operation = null, status = null, loadPhaseElapsedSec = 0, loadStopping = false)
                }
            }
        }
    }
}

internal suspend fun runVerifiedLoad(
    config: LoadConfig,
    initialPlan: DevicePlan?,
    verifyInputs: suspend (DevicePlan?) -> Unit,
    onUnavailable: (CandidateScmiUnavailable) -> Unit,
    thermalStatus: () -> Int?,
    measure: suspend () -> LoadStats?,
): LoadRun? {
    var plan = initialPlan
    suspend fun verify() {
        try {
            verifyInputs(plan)
        } catch (failure: CandidateScmiUnavailable) {
            // Keep checking CPU state even after dropping the optional voltage model.
            plan = null
            onUnavailable(failure)
        }
    }
    verify()
    val start = thermalStatus()
    val stats = measure() ?: return null
    val end = thermalStatus()
    verify()
    return LoadRun(config, plan?.current.orEmpty(), stats, start, end)
}

package io.washy.sm8750.tuner

import androidx.annotation.StringRes

internal enum class Operation {
    READING, EXPORTING_DIAGNOSTICS, WRITING_CDT, BACKUP_CDT, EXPORTING_CDT, REBOOTING, LOADING,
}

internal enum class RebootPrompt { ENABLED_CDT, RESTORED_CDT }

internal data class CorePreset(@param:StringRes val labelRes: Int, val cores: Set<Int>)

internal val BENCHMARK_DURATIONS_SECONDS = listOf(15, 30, 60)

internal data class ScreenState(
    val plan: DevicePlan? = null,
    val benchmarkDevice: BenchmarkDevice? = null,
    val defaultTopology: CpuTopology = CpuTopology.DUAL_6_2,
    val cdtPartition: CdtPartition? = null,
    val cdtUncertain: Boolean = false,
    val operation: Operation? = null,
    val status: String? = null,
    val loadPhaseElapsedSec: Int = 0,
    val loadStopping: Boolean = false,
    val error: String? = null,
    val cdtFailureFeedback: Boolean = false,
    val hasCdtFailureLog: Boolean = false,
    val cdtLogExportComplete: Boolean = false,
    val cdtWriteFailurePrompt: CdtWriteFailureGuidance? = null,
    val cdtBuiltExportBootId: String? = null,
    val compatibilityReport: CompatibilityReport? = null,
    val diagnosticMissingFiles: Int? = null,
    val cdtBackupResult: CdtBackupResult? = null,
    val rebootPrompt: RebootPrompt? = null,
    val pendingRestoreNoBackup: Boolean = false,
    val cores: Set<Int> = (0..7).toSet(),
    val threads: String = "8",
    val durationSeconds: Int = BENCHMARK_DURATIONS_SECONDS.first(),
    val frequencyMode: FrequencyMode = FrequencyMode.MAX,
    val workload: WorkloadKind = WorkloadKind.FP,
    val fixedFrequencies: Map<Int, Int> = emptyMap(),
    val lastRun: LoadRun? = null,
) {
    val topology: CpuTopology
        get() = benchmarkDevice?.topology ?: plan?.topology ?: defaultTopology

    fun rejectFixedCandidate(): ScreenState {
        val device = benchmarkDevice ?: return this
        if (device.fixedModule != ModuleAvailability.CANDIDATE) return this
        return copy(
            benchmarkDevice = device.copy(fixedModule = ModuleAvailability.UNAVAILABLE),
            frequencyMode = FrequencyMode.SYSTEM,
        )
    }

    val cdtEnableBootId: String?
        get() = when {
            cdtUncertain -> null
            cdtPartition?.standalone == true -> cdtPartition.takeIf { it.canEnableWithoutPlan }?.bootId
            else -> plan?.takeIf { it.state == PlanState.STOCK_UNMODIFIED && it.cdtFlashSupported }?.bootId
        }

    val benchmarkOnline: Set<Int> get() = benchmarkDevice?.online ?: plan?.online.orEmpty()
    val benchmarkFrequencies: Map<Int, List<Int>>
        get() = benchmarkDevice?.frequencies ?: plan?.current.orEmpty().frequenciesByDomain()

    val config: LoadConfig?
        get() {
            if (frequencyMode == FrequencyMode.FIXED && benchmarkDevice?.canAttemptFixed == false) return null
            val threadCount = threads.toIntOrNull() ?: return null
            val activeTopology = topology
            val domains = cores.mapNotNull { activeTopology.clusterForCore(it)?.domain }.toSet()
            val targets = if (frequencyMode == FrequencyMode.FIXED) domains.mapNotNull { domain ->
                val frequencies = benchmarkFrequencies[domain].orEmpty()
                val selected = fixedFrequencies[domain]?.takeIf { it in frequencies }
                    ?: frequencies.maxOrNull()
                selected?.let { domain to it }
            }.toMap() else emptyMap()
            return LoadConfig(
                cores = cores,
                threads = threadCount,
                seconds = durationSeconds,
                mode = frequencyMode,
                targets = targets,
                workload = workload,
                topology = activeTopology,
            ).takeIf { it.valid }
        }
}

internal data class CrashLogState(
    val entries: List<CrashEntry> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

internal data class CprRailUiState(
    val overview: CprRailOverview? = null,
    val loading: Boolean = false,
    val error: String? = null,
) {
    fun refreshFailed(message: String) = copy(overview = null, loading = false, error = message)
}

package io.washy.sm8750.tuner.ui

import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.BatteryManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.BENCHMARK_DURATIONS_SECONDS
import io.washy.sm8750.tuner.BenchmarkDevice
import io.washy.sm8750.tuner.CpuTopology
import io.washy.sm8750.tuner.FrequencyMode
import io.washy.sm8750.tuner.ModuleAvailability
import io.washy.sm8750.tuner.Operation
import io.washy.sm8750.tuner.R
import io.washy.sm8750.tuner.ScreenState
import io.washy.sm8750.tuner.WorkloadKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BenchmarkScreen(
    state: ScreenState,
    onPreset: (Set<Int>) -> Unit,
    onCore: (Int) -> Unit,
    onThreads: (String) -> Unit,
    onDuration: (Int) -> Unit,
    onMode: (FrequencyMode) -> Unit,
    onWorkload: (WorkloadKind) -> Unit,
    onFrequency: (Int, Int) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = state.operation == Operation.LOADING
    val online = state.benchmarkOnline
    val editable = state.operation == null && online.isNotEmpty()
    val config = state.config
    val context = LocalContext.current
    val batteryTemp = remember(context, state.operation) {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeUnless { it == Int.MIN_VALUE }
    }

    val topology = state.topology
    val corePresets = remember(topology) { topology.corePresets() }

    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var detailsSheetOpen by rememberSaveable { mutableStateOf(false) }

    val matchingPreset = remember(state.cores, online, corePresets) {
        corePresets.firstOrNull { preset ->
            val avail = preset.cores.intersect(online)
            avail.isNotEmpty() && avail == state.cores
        }
    }
    val fixedLabel = stringResource(
        if (state.benchmarkDevice?.fixedModule == ModuleAvailability.CANDIDATE) R.string.freq_mode_fixed_trial
        else R.string.freq_mode_fixed,
    )
    val freqModeLabel = when (state.frequencyMode) {
        FrequencyMode.SYSTEM -> stringResource(R.string.freq_mode_system)
        FrequencyMode.MAX -> stringResource(R.string.freq_mode_max)
        FrequencyMode.FIXED -> fixedLabel
    }
    val workloadLabel = stringResource(state.workload.labelRes)
    val threadCount = state.threads.toIntOrNull() ?: state.cores.size.coerceAtLeast(1)

    Column(modifier.fillMaxSize()) {
        ScreenHeading(stringResource(R.string.benchmark_title)) {
            if (batteryTemp != null) {
                StatusPill(
                    text = stringResource(R.string.benchmark_battery_temp, decimal(batteryTemp / 10.0)),
                    tone = Tone.NEUTRAL,
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "primary_card") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.benchmark_section_plan),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (preset in corePresets) {
                                    val available = preset.cores.any { it in online }
                                    FilterChip(
                                        selected = matchingPreset == preset,
                                        enabled = editable && available,
                                        onClick = { onPreset(preset.cores) },
                                        label = { Text(stringResource(preset.labelRes)) },
                                    )
                                }
                                if (matchingPreset == null && state.cores.isNotEmpty()) {
                                    FilterChip(
                                        selected = true,
                                        enabled = editable,
                                        onClick = { advancedExpanded = true },
                                        label = { Text(stringResource(R.string.benchmark_cores_custom, state.cores.size)) },
                                    )
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.benchmark_duration),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (seconds in BENCHMARK_DURATIONS_SECONDS) {
                                    FilterChip(
                                        selected = state.durationSeconds == seconds,
                                        enabled = editable,
                                        onClick = { onDuration(seconds) },
                                        label = { Text(stringResource(R.string.benchmark_seconds, seconds)) },
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = if (running) onStop else onStart,
                            enabled = if (running) !state.loadStopping else editable && config != null && online.containsAll(state.cores),
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            if (running) {
                                ExpressiveLoadingIndicator(Modifier.size(20.dp), color = LocalContentColor.current)
                            } else {
                                SymbolIcon(TunerSymbol.PLAY, Modifier.size(18.dp))
                            }
                            Text(
                                when {
                                    !running -> stringResource(R.string.benchmark_start)
                                    state.loadStopping -> stringResource(R.string.benchmark_stopping)
                                    else -> stringResource(R.string.benchmark_stop)
                                },
                                Modifier.padding(start = 8.dp),
                            )
                        }

                        if (running) {
                            val total = state.durationSeconds.coerceAtLeast(1)
                            val elapsed = state.loadPhaseElapsedSec.coerceIn(0, total)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LinearProgressIndicator(
                                    progress = { elapsed.toFloat() / total.toFloat() },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = stringResource(R.string.benchmark_elapsed, elapsed, total),
                                    modifier = Modifier.align(Alignment.End),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "advanced") {
                Surface(
                    modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { advancedExpanded = !advancedExpanded }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.benchmark_advanced),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.benchmark_advanced_summary,
                                        threadCount,
                                        freqModeLabel,
                                        workloadLabel,
                                    ),
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            SymbolIcon(
                                symbol = if (advancedExpanded) TunerSymbol.UP else TunerSymbol.DOWN,
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        AnimatedVisibility(visible = advancedExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                                CoreGrid(
                                    topology = topology,
                                    online = online,
                                    selected = state.cores,
                                    editable = editable,
                                    onCore = onCore,
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        stringResource(R.string.benchmark_threads),
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    val minThreads = state.cores.size.coerceAtLeast(1)
                                    StepperButton(
                                        label = "−",
                                        description = stringResource(R.string.benchmark_threads_dec),
                                        enabled = editable && threadCount > minThreads,
                                        onClick = { onThreads((threadCount - 1).toString()) },
                                    )
                                    Text(
                                        text = threadCount.toString(),
                                        modifier = Modifier.width(36.dp),
                                        style = MaterialTheme.typography.titleMedium.tabular(),
                                        textAlign = TextAlign.Center,
                                    )
                                    StepperButton(
                                        label = "+",
                                        description = stringResource(R.string.benchmark_threads_inc),
                                        enabled = editable && threadCount < 32,
                                        onClick = { onThreads((threadCount + 1).toString()) },
                                    )
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        stringResource(R.string.benchmark_freq_mode),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        for ((mode, label) in listOf(
                                            FrequencyMode.SYSTEM to stringResource(R.string.freq_mode_system),
                                            FrequencyMode.MAX to stringResource(R.string.freq_mode_max),
                                            FrequencyMode.FIXED to fixedLabel,
                                        )) {
                                            FilterChip(
                                                selected = mode == state.frequencyMode,
                                                enabled = editable && (mode != FrequencyMode.FIXED || state.benchmarkDevice?.canAttemptFixed != false),
                                                onClick = { onMode(mode) },
                                                label = { Text(label) },
                                            )
                                        }
                                    }
                                }

                                if (state.frequencyMode == FrequencyMode.FIXED) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        for (cluster in topology.clusters) {
                                            if (cluster.cores.none { it in state.cores }) continue
                                            val domain = cluster.domain
                                            val levels = state.benchmarkFrequencies[domain].orEmpty()
                                            if (levels.isNotEmpty()) {
                                                val target = config?.targets?.get(domain) ?: state.fixedFrequencies[domain] ?: levels.last()
                                                SettingsMenu(
                                                    label = clusterTitle(cluster, domain),
                                                    value = ghz(target),
                                                    choices = levels.asReversed(),
                                                    format = { level -> "${decimal(level / 1000.0)} MHz" },
                                                    enabled = editable,
                                                    choose = { onFrequency(domain, it) },
                                                )
                                            }
                                        }
                                    }
                                }

                                val workloadLabels = WorkloadKind.entries.associateWith { stringResource(it.labelRes) }
                                SettingsMenu(
                                    label = stringResource(R.string.benchmark_workload),
                                    value = workloadLabels.getValue(state.workload),
                                    choices = WorkloadKind.entries,
                                    format = { workloadLabels.getValue(it) },
                                    enabled = editable,
                                    choose = onWorkload,
                                )
                            }
                        }
                    }
                }
            }

            if (online.isEmpty() && !running) {
                item(key = "hint") {
                    Text(
                        stringResource(R.string.benchmark_refresh_first),
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val run = state.lastRun
            if (run != null) {
                item(key = "last_run") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            GroupSectionLabel(stringResource(R.string.benchmark_last_run))
                            if (run.thermalStart != null && run.thermalEnd != null) {
                                StatusPill(
                                    text = stringResource(R.string.benchmark_thermal, run.thermalStart, run.thermalEnd),
                                    tone = Tone.NEUTRAL,
                                )
                            }
                        }
                        RunKpiGrid(summary = run.summarizeStress(), run = run)
                        Surface(
                            onClick = { detailsSheetOpen = true },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.benchmark_view_details),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                SymbolIcon(TunerSymbol.NEXT, Modifier.size(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

    val lastRun = state.lastRun
    if (detailsSheetOpen && lastRun != null) {
        val maxHeight = containerHeightFraction(0.74f)
        ModalBottomSheet(
            onDismissRequest = { detailsSheetOpen = false },
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.benchmark_details_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                RunTechnicalDetails(run = lastRun)
            }
        }
    }
}

@Composable
private fun CoreGrid(
    topology: CpuTopology,
    online: Set<Int>,
    selected: Set<Int>,
    editable: Boolean,
    onCore: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 4.dp
        val capacity = ((maxWidth + gap) / (44.dp + gap)).toInt().coerceAtLeast(1)
        val columns = if (capacity >= 6) 6 else capacity.coerceAtMost(3)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (cluster in topology.clusters) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        clusterTitle(cluster, cluster.domain),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    for (row in cluster.cores.chunked(columns)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            for ((index, core) in row.withIndex()) {
                                val start = if (index == 0) 12.dp else 4.dp
                                val end = if (index == row.lastIndex) 12.dp else 4.dp
                                CoreChoice(
                                    core = core,
                                    available = core in online,
                                    selected = core in selected && core in online,
                                    editable = editable,
                                    onClick = { onCore(core) },
                                    shape = RoundedCornerShape(start, end, end, start),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoreChoice(
    core: Int,
    available: Boolean,
    selected: Boolean,
    editable: Boolean,
    onClick: () -> Unit,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val coreDescription = if (available) "CPU$core" else stringResource(R.string.benchmark_core_offline_desc, core)
    Surface(
        selected = selected,
        onClick = onClick,
        enabled = editable && available,
        modifier = modifier.semantics { contentDescription = coreDescription },
        shape = shape,
        color = when {
            selected -> colors.primary
            available -> colors.surfaceContainerLow
            else -> colors.surfaceContainerHigh
        },
        contentColor = when {
            selected -> colors.onPrimary
            available -> colors.onSurface
            else -> colors.onSurfaceVariant
        },
        border = if (available && !selected) BorderStroke(1.dp, colors.outlineVariant) else null,
    ) {
        Column(
            modifier = Modifier.heightIn(min = 44.dp).padding(vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                core.toString(),
                style = MaterialTheme.typography.labelLarge.tabular(),
                fontWeight = if (selected) FontWeight.SemiBold else null,
            )
            if (!available) {
                Text(
                    stringResource(R.string.benchmark_core_offline),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StepperButton(
    label: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(44.dp).semantics { contentDescription = description },
        shape = RoundedCornerShape(12.dp),
        color = scheme.surfaceContainerHigh,
        contentColor = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.45f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun <T> SettingsMenu(
    label: String,
    value: String,
    choices: List<T>,
    format: (T) -> String,
    enabled: Boolean,
    choose: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(value, style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                SymbolIcon(TunerSymbol.DOWN, Modifier.size(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (choice in choices) {
                DropdownMenuItem(text = { Text(format(choice)) }, onClick = { choose(choice); expanded = false })
            }
        }
    }
}

@Preview(widthDp = 380, showBackground = true)
@Preview(widthDp = 380, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun BenchmarkScreenPreview() {
    TunerTheme {
        BenchmarkScreen(
            state = ScreenState(
                benchmarkDevice = BenchmarkDevice("preview", (0..7).toSet(), mapOf(1 to listOf(4_320_000)), ModuleAvailability.AVAILABLE),
                cores = (0..7).toSet(),
                threads = "8",
                durationSeconds = 30,
            ),
            onPreset = {}, onCore = {}, onThreads = {}, onDuration = {}, onMode = {},
            onWorkload = {}, onFrequency = { _, _ -> }, onStart = {}, onStop = {},
        )
    }
}

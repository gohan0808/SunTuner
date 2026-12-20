package io.washy.sm8750.tuner.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.BaselineSource
import io.washy.sm8750.tuner.ClusterRole
import io.washy.sm8750.tuner.ClusterSpec
import io.washy.sm8750.tuner.CprRailUiState
import io.washy.sm8750.tuner.DevicePlan
import io.washy.sm8750.tuner.Level
import io.washy.sm8750.tuner.Operation
import io.washy.sm8750.tuner.PlanState
import io.washy.sm8750.tuner.R
import io.washy.sm8750.tuner.ScreenState
import io.washy.sm8750.tuner.VoltagePlanService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoltageScreen(
    state: ScreenState,
    onRefresh: () -> Unit,
    onCheckCompatibility: () -> Unit,
    onBackupCdt: () -> Unit,
    onEnableCdt: () -> Unit,
    onRestoreCdt: () -> Unit,
    onRestoreCdtFromFile: () -> Unit,
    onRebootNow: () -> Unit,
    modifier: Modifier = Modifier,
    cprRails: CprRailUiState = CprRailUiState(),
    showSystemRailErrors: Boolean = false,
) {
    val device = state.plan
    val currentLevels = device?.current.orEmpty()
    val showPower = currentLevels.firstOrNull()?.let { it.coefficient == null } == true
    val partition = state.cdtPartition
    val systemFrequencies = if (partition?.standalone == true && device == null) {
        state.benchmarkDevice?.frequencies.orEmpty()
    } else emptyMap()
    val cdtDisk = partition?.disk ?: device?.cdtDisk
    val legacyCdt = cdtDisk == "legacy_v6"
    val cdtState = when {
        state.cdtUncertain -> null
        partition != null -> partition.state
        else -> device?.state
    }
    var confirmEnable by rememberSaveable { mutableStateOf(false) }
    var confirmRestore by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var sheetDomain by rememberSaveable { mutableStateOf<Int?>(null) }
    var selectedRailId by rememberSaveable { mutableStateOf<Int?>(null) }

    val (overview, key7State) = remember(cprRails.overview, device, partition, state.cdtUncertain) {
        VoltagePlanService.resolve(cprRails.overview, device, partition, state.cdtUncertain)
    }

    if (confirmEnable) {
        AlertDialog(
            onDismissRequest = { confirmEnable = false },
            title = { Text(stringResource(R.string.cdt_confirm_enable_title)) },
            text = { Text(stringResource(R.string.cdt_confirm_enable_body)) },
            confirmButton = {
                Button(onClick = { confirmEnable = false; onEnableCdt() }) {
                    Text(stringResource(R.string.cdt_confirm_enable_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnable = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    if (confirmRestore) {
        val recoveryRequired = cdtState == PlanState.CDT_RECOVERY_REQUIRED
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text(stringResource(R.string.cdt_confirm_restore_title)) },
            text = {
                Column {
                    Text(
                        when {
                            legacyCdt -> stringResource(R.string.cdt_confirm_restore_legacy)
                            recoveryRequired -> stringResource(R.string.cdt_confirm_restore_mismatch)
                            else -> stringResource(R.string.cdt_confirm_restore_default)
                        },
                    )
                    TextButton(onClick = { confirmRestore = false; onRestoreCdtFromFile() }) {
                        Text(stringResource(R.string.cdt_restore_from_file))
                    }
                }
            },
            confirmButton = {
                Button(onClick = { confirmRestore = false; onRestoreCdt() }) {
                    Text(stringResource(R.string.cdt_restore_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestore = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    val busy = state.operation != null
    val cdtWritten = cdtDisk == "slt_enabled" || legacyCdt
    val actionState = if (cdtState == PlanState.STOCK_UNMODIFIED &&
        device?.state == PlanState.EXTERNAL_RUNTIME
    ) PlanState.EXTERNAL_RUNTIME else cdtState
    val showPrimaryAction = when (actionState) {
        PlanState.STOCK_UNMODIFIED -> state.cdtEnableBootId != null
        PlanState.CDT_WRITTEN, PlanState.CDT_RECOVERY_REQUIRED, PlanState.EXTERNAL_RUNTIME -> true
        PlanState.CORRUPT_CDT, null -> !state.cdtUncertain && partition?.canRestore == true
    }
    val topology = state.topology
    val comparisonBaseline = device?.takeIf {
        !showPower && !it.cdtPendingReboot && it.baselineSource == BaselineSource.PERSISTED &&
            (it.state == PlanState.CDT_WRITTEN || it.state == PlanState.EXTERNAL_RUNTIME)
    }?.baseline
    val tables = remember(currentLevels, comparisonBaseline, topology) {
        val stockByDomain = comparisonBaseline.orEmpty().groupBy(Level::domain)
        currentLevels.groupBy(Level::domain).entries
            .sortedBy { (domain, _) -> topology.orderIndexForDomain(domain) }
            .map { (domain, levels) ->
                val baseline = stockByDomain[domain].orEmpty().filter { it.millivolts != null }.associateBy(Level::khz)
                VoltageTable(domain, topology.clusterForDomain(domain), levels.sortedByDescending(Level::khz), baseline)
            }
    }

    Column(modifier.fillMaxSize()) {
        ScreenHeading(stringResource(R.string.voltage_title)) {
            TonalAction(
                TunerSymbol.REFRESH,
                stringResource(R.string.action_refresh),
                !busy && !cprRails.loading,
                loading = state.operation == Operation.READING || cprRails.loading,
                onClick = onRefresh,
            )
            Box {
                TonalAction(TunerSymbol.MORE, stringResource(R.string.voltage_more_desc), !busy) {
                    menuOpen = true
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    val hasPartitionInfo = partition != null || device != null
                    if (hasPartitionInfo && !cdtWritten && !state.cdtUncertain) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.cdt_backup_button)) },
                            onClick = {
                                menuOpen = false
                                onBackupCdt()
                            },
                        )
                    }
                    if (hasPartitionInfo && !state.cdtUncertain) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.cdt_restore_from_file)) },
                            onClick = {
                                menuOpen = false
                                onRestoreCdtFromFile()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.compatibility_check)) },
                        onClick = {
                            menuOpen = false
                            onCheckCompatibility()
                        },
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (showPrimaryAction) {
                item(key = "primary_action") {
                    VoltagePrimaryAction(
                        actionState = actionState,
                        canRestore = cdtWritten || partition?.canRestore == true || device?.hasCdtBackup == true,
                        busy = busy,
                        onAskEnable = { confirmEnable = true },
                        onAskRestore = { confirmRestore = true },
                        onRebootNow = onRebootNow,
                    )
                }
            }

            if (tables.isEmpty() && systemFrequencies.isEmpty() && !busy && state.error == null) {
                item(key = "empty") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Text(
                            when {
                                partition?.standalone == true -> stringResource(R.string.voltage_plan_unavailable)
                                state.benchmarkDevice?.voltagePlanSupported == false ->
                                    stringResource(R.string.voltage_plan_missing_module)
                                else -> stringResource(R.string.voltage_plan_tap_refresh)
                            },
                            modifier = Modifier.padding(18.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (systemFrequencies.isNotEmpty()) {
                item(key = "system_freqs") {
                    val entries = systemFrequencies.entries
                        .sortedBy { (domain, _) -> topology.orderIndexForDomain(domain) }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        GroupSectionLabel(stringResource(R.string.voltage_section_clusters))
                        entries.forEachIndexed { index, (domain, frequencies) ->
                            val cluster = topology.clusterForDomain(domain)
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = listSegmentShape(index, entries.size),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(clusterTitle(cluster, domain), style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        frequencies.asReversed().joinToString(" · ") { decimal(it / 1000.0) } + " MHz",
                                        style = MaterialTheme.typography.bodySmall.tabular(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (tables.isNotEmpty() && !showPower) {
                item(key = "chart") {
                    VoltageChartCard(
                        tables = tables,
                        estimated = device?.estimatedScmiVoltage == true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (tables.isNotEmpty()) {
                item(key = "clusters") {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        GroupSectionLabel(stringResource(R.string.voltage_section_clusters))
                        tables.forEachIndexed { index, table ->
                            ClusterSummaryRow(
                                table = table,
                                showPower = showPower,
                                shape = listSegmentShape(index, tables.size),
                                onClick = { sheetDomain = table.domain },
                            )
                        }
                    }
                }
            }

            systemRailSections(
                cprRails = cprRails.copy(overview = overview),
                key7State = key7State,
                showErrors = showSystemRailErrors,
                onSelectRail = { selectedRailId = it },
            )
        }
    }

    val activeSheetTable = tables.firstOrNull { it.domain == sheetDomain }
    if (activeSheetTable != null) {
        ModalBottomSheet(
            onDismissRequest = { sheetDomain = null },
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            VoltageDetailSheet(
                tables = tables,
                selectedTable = activeSheetTable,
                showPower = showPower,
                onSelectDomain = { sheetDomain = it },
            )
        }
    }

    val selectedRail = overview?.rails?.firstOrNull { it.id == selectedRailId }
    if (selectedRail != null) {
        ModalBottomSheet(
            onDismissRequest = { selectedRailId = null },
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            RailDetailSheet(
                rail = selectedRail,
                key7State = key7State,
            )
        }
    }
}

internal data class VoltageTable(
    val domain: Int,
    val cluster: ClusterSpec?,
    val levels: List<Level>,
    val baseline: Map<Int, Level>,
) {
    val role: ClusterRole
        get() = cluster?.role ?: if (domain == 0) ClusterRole.LITTLE else ClusterRole.BIG

    val maxDropMv: Int?
        get() = levels.mapNotNull { lvl ->
            val cur = lvl.millivolts ?: return@mapNotNull null
            val base = baseline[lvl.khz]?.millivolts ?: return@mapNotNull null
            cur - base
        }.minOrNull()?.takeIf { it < 0 }

    val minMv: Int? get() = levels.mapNotNull { it.millivolts }.minOrNull()
    val maxMv: Int? get() = levels.mapNotNull { it.millivolts }.maxOrNull()
    val minKhz: Int get() = levels.minOfOrNull { it.khz } ?: 0
    val maxKhz: Int get() = levels.maxOfOrNull { it.khz } ?: 0
}

@Composable
internal fun clusterTitle(cluster: ClusterSpec?, domain: Int): String =
    if (cluster != null) stringResource(cluster.role.titleRes)
    else when (domain) {
        0 -> stringResource(R.string.voltage_cluster_little)
        1 -> stringResource(R.string.voltage_cluster_big)
        else -> stringResource(R.string.voltage_cluster_generic, domain)
    }

@Composable
internal fun clusterShortLabel(cluster: ClusterSpec?, domain: Int): String =
    if (cluster != null) stringResource(cluster.role.shortLabelRes)
    else when (domain) {
        0 -> stringResource(R.string.voltage_cluster_short_little)
        1 -> stringResource(R.string.voltage_cluster_short_big)
        else -> "C$domain"
    }

@Composable
private fun VoltagePrimaryAction(
    actionState: PlanState?,
    canRestore: Boolean,
    busy: Boolean,
    onAskEnable: () -> Unit,
    onAskRestore: () -> Unit,
    onRebootNow: () -> Unit,
) {
    val buttonModifier = Modifier.fillMaxWidth().height(50.dp)
    val buttonShape = MaterialTheme.shapes.large
    when (actionState) {
        PlanState.STOCK_UNMODIFIED -> {
            Button(
                onClick = onAskEnable,
                enabled = !busy,
                modifier = buttonModifier,
                shape = buttonShape,
            ) {
                Text(stringResource(R.string.cdt_enable_button))
            }
        }
        PlanState.CDT_WRITTEN -> {
            FilledTonalButton(
                onClick = onAskRestore,
                enabled = !busy,
                modifier = buttonModifier,
                shape = buttonShape,
            ) {
                Text(stringResource(R.string.cdt_restore_stock_button))
            }
        }
        PlanState.CDT_RECOVERY_REQUIRED -> {
            Button(
                onClick = onAskRestore,
                enabled = !busy,
                modifier = buttonModifier,
                shape = buttonShape,
            ) {
                Text(stringResource(R.string.cdt_restore_partition_button))
            }
        }
        PlanState.EXTERNAL_RUNTIME -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onRebootNow,
                    enabled = !busy,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = buttonShape,
                ) { Text(stringResource(R.string.action_reboot)) }
                if (canRestore) {
                    FilledTonalButton(
                        onClick = onAskRestore,
                        enabled = !busy,
                        modifier = Modifier.height(50.dp),
                        shape = buttonShape,
                    ) { Text(stringResource(R.string.cdt_restore_button)) }
                }
            }
        }
        PlanState.CORRUPT_CDT, null -> {
            FilledTonalButton(
                onClick = onAskRestore,
                enabled = !busy,
                modifier = buttonModifier,
                shape = buttonShape,
            ) { Text(stringResource(R.string.cdt_restore_button)) }
        }
    }
}

@Composable
private fun ClusterSummaryRow(
    table: VoltageTable,
    showPower: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    val accent = voltageClusterColor(table.role)
    val drop = if (showPower) null else table.maxDropMv
    val trailingText = when {
        drop != null -> stringResource(R.string.voltage_max_drop, drop)
        !showPower && table.minMv != null && table.maxMv != null ->
            stringResource(R.string.voltage_range_mv, table.minMv!!, table.maxMv!!)
        else -> "${table.levels.size}"
    }
    val trailingColor = if (drop != null) TunerThemeTokens.extended.positive else MaterialTheme.colorScheme.onSurface

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = clusterTitle(table.cluster, table.domain),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(
                        R.string.voltage_cluster_meta,
                        decimal(table.minKhz / 1_000_000.0, 2),
                        decimal(table.maxKhz / 1_000_000.0, 2),
                        table.levels.size,
                    ),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = trailingText,
                style = MaterialTheme.typography.titleSmall.tabular().copy(
                    fontWeight = if (drop != null) FontWeight.Bold else FontWeight.Medium,
                ),
                color = trailingColor,
            )
            SymbolIcon(TunerSymbol.NEXT, Modifier.size(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Preview(name = "Light", widthDp = 380, heightDp = 760, showBackground = true)
@Preview(name = "Dark", widthDp = 380, heightDp = 760, uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun VoltageScreenPreview() {
    fun levels(offsetMv: Int) = (0..1).flatMap { domain ->
        (0..4).map { index ->
            val khz = 600_000 + domain * 500_000 + index * (850_000 + domain * 50_000)
            val mv = 584 + domain * 40 + index * 96 + offsetMv
            val power = (100L * khz * mv * mv / 1_000_000_000).toInt()
            Level(domain, index, khz, power, 100)
        }
    }
    val state = ScreenState(
        plan = DevicePlan(
            bootId = "preview",
            state = PlanState.CDT_WRITTEN,
            cdtDisk = "slt_enabled",
            cdtKey7 = "enabled",
            hasCdtBackup = true,
            cdtPlatform = "",
            bootCdt = "applied",
            bootPlatformInfo = "",
            apnsSlot = "",
            baselineSource = BaselineSource.PERSISTED,
            online = (0..7).toSet(),
            baseline = levels(24),
            current = levels(0),
            estimatedScmiVoltage = true,
        ),
    )
    TunerTheme {
        Scaffold { padding ->
            VoltageScreen(
                state = state,
                onRefresh = {}, onCheckCompatibility = {}, onBackupCdt = {}, onEnableCdt = {}, onRestoreCdt = {},
                onRestoreCdtFromFile = {}, onRebootNow = {},
                modifier = Modifier.padding(padding),
            )
        }
    }
}

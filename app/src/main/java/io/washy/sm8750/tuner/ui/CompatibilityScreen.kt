package io.washy.sm8750.tuner.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.CompatibilityReport
import io.washy.sm8750.tuner.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompatibilityScreen(
    report: CompatibilityReport,
    saving: Boolean,
    missingFiles: Int?,
    error: String?,
    onSave: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.compat_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    TextButton(onClick = onBack, enabled = !saving) { Text(stringResource(R.string.action_back)) }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (error != null) {
                        Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    } else if (missingFiles != null) {
                        Text(
                            if (missingFiles == 0) stringResource(R.string.compat_saved_all)
                            else stringResource(R.string.compat_saved_partial, missingFiles),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(onClick = onSave, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (saving) ExpressiveLoadingIndicator(Modifier.size(24.dp), color = LocalContentColor.current)
                            Text(if (saving) stringResource(R.string.compat_saving) else stringResource(R.string.compat_save))
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            report.model.ifBlank { stringResource(R.string.compat_unknown_model) },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (report.kernel.isNotBlank()) {
                            Text(report.kernel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CompatibilityRow(
                            stringResource(R.string.compat_root_probe),
                            if (report.rootCollected) stringResource(R.string.compat_collected) to Tone.POSITIVE
                            else stringResource(R.string.compat_not_collected) to Tone.WARNING,
                        )
                        if (report.rootCollected) {
                            HorizontalDivider()
                            CompatibilityRow(stringResource(R.string.compat_cdt_partition), when {
                                report.recoveryPending -> stringResource(R.string.compat_cdt_recovery_pending) to Tone.WARNING
                                report.cdtDisk == "legacy_v6" -> stringResource(R.string.compat_cdt_legacy) to Tone.WARNING
                                report.cdtDisk == "slt_enabled" -> stringResource(R.string.compat_cdt_written) to Tone.INFO
                                report.cdtDisk in setOf("empty", "stock") -> stringResource(R.string.compat_cdt_stock) to Tone.NEUTRAL
                                report.cdtDisk == "corrupt" -> stringResource(R.string.compat_cdt_corrupt) to Tone.DANGER
                                report.cdtRead == "partition_not_found" -> stringResource(R.string.compat_cdt_not_found) to Tone.WARNING
                                else -> stringResource(R.string.compat_cdt_unknown) to Tone.WARNING
                            })
                            if (report.cdtLayout != null) {
                                HorizontalDivider()
                                CompatibilityRow(stringResource(R.string.compat_cdt_layout), when (report.cdtLayout) {
                                    "v3_6" -> stringResource(R.string.compat_layout_v3_6) to Tone.INFO
                                    "v4_v5_7" -> stringResource(R.string.compat_layout_v4_v5_7) to Tone.INFO
                                    "v6_9" -> stringResource(R.string.compat_layout_v6_9) to Tone.INFO
                                    "v6_10" -> stringResource(R.string.compat_layout_v6_10) to Tone.INFO
                                    "v6_legacy_7" -> stringResource(R.string.compat_layout_v6_legacy) to Tone.WARNING
                                    else -> stringResource(R.string.compat_layout_unrecognized) to Tone.WARNING
                                })
                                CompatibilityRow(stringResource(R.string.compat_layout_source), when (report.cdtLayoutSource) {
                                    "active_xbl_config" -> stringResource(R.string.compat_source_xbl_config) to Tone.INFO
                                    "cdt_and_active_xbl_config" -> stringResource(R.string.compat_source_cdt_and_xbl) to Tone.INFO
                                    "cdt" -> stringResource(R.string.compat_source_cdt) to Tone.INFO
                                    "platform" -> stringResource(R.string.compat_source_platform) to Tone.INFO
                                    "legacy_app" -> stringResource(R.string.compat_source_legacy_app) to Tone.WARNING
                                    else -> stringResource(R.string.compat_source_none) to Tone.WARNING
                                })
                                CompatibilityRow(stringResource(R.string.compat_layout_check), when (report.cdtLayoutCheck) {
                                    "restore_required" -> stringResource(R.string.compat_check_restore_required) to Tone.WARNING
                                    "ambiguous" -> stringResource(R.string.compat_check_ambiguous) to Tone.WARNING
                                    "unavailable" -> stringResource(R.string.compat_check_unavailable) to Tone.WARNING
                                    "no_match" -> stringResource(R.string.compat_check_no_match) to Tone.WARNING
                                    "no_space" -> stringResource(R.string.compat_check_no_space) to Tone.WARNING
                                    "confirmed" -> when {
                                        report.cdtLayoutCanEnable -> stringResource(R.string.compat_check_confirmed) to Tone.POSITIVE
                                        report.cdtDisk == "slt_enabled" -> stringResource(R.string.compat_check_parsed) to Tone.INFO
                                        else -> stringResource(R.string.compat_check_no_space) to Tone.WARNING
                                    }
                                    else -> stringResource(R.string.compat_check_unconfirmed) to Tone.WARNING
                                })
                            }
                            HorizontalDivider()
                            CompatibilityRow(stringResource(R.string.compat_cdt_ro), when {
                                "1" in report.readOnlyFlags -> stringResource(R.string.compat_ro_detected) to Tone.WARNING
                                "0" in report.readOnlyFlags -> stringResource(R.string.compat_ro_none) to Tone.NEUTRAL
                                else -> stringResource(R.string.compat_ro_unreadable) to Tone.WARNING
                            })
                            if (report.basebandGuardActive) {
                                HorizontalDivider()
                                CompatibilityRow(
                                    stringResource(R.string.compat_kernel_wp),
                                    stringResource(R.string.compat_bbg_detected) to Tone.WARNING,
                                )
                            }
                            HorizontalDivider()
                            CompatibilityRow(stringResource(R.string.compat_scmi), when (report.scmiBus) {
                                "present" -> stringResource(R.string.compat_scmi_present) to Tone.INFO
                                "unavailable" -> stringResource(R.string.compat_scmi_unavailable) to Tone.WARNING
                                else -> stringResource(R.string.compat_unknown) to Tone.NEUTRAL
                            })
                            HorizontalDivider()
                            CompatibilityRow(stringResource(R.string.compat_selinux), when (report.selinuxMode) {
                                "Enforcing" -> stringResource(R.string.compat_selinux_enforcing) to Tone.INFO
                                "Permissive" -> stringResource(R.string.compat_selinux_permissive) to Tone.WARNING
                                "Disabled" -> stringResource(R.string.compat_selinux_disabled) to Tone.WARNING
                                else -> stringResource(R.string.compat_unknown) to Tone.NEUTRAL
                            })
                        } else {
                            Text(stringResource(R.string.compat_no_root_hint), style = MaterialTheme.typography.bodySmall)
                        }
                        if (report.rootCollected) {
                            Text(
                                stringResource(
                                    if (report.hasVplanPartitions) R.string.compat_archive_hint_vplan
                                    else R.string.compat_archive_hint,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompatibilityRow(label: String, status: Pair<String, Tone>) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium)
        StatusPill(status.first, status.second)
    }
}

@Preview(showBackground = true)
@Composable
private fun CompatibilityScreenPreview() {
    TunerTheme {
        CompatibilityScreen(
            report = CompatibilityReport(
                "MODEL=PJZ110\nKERNEL=6.6.89-android15\n",
                "CDT_DISK=stock\nCDT_BLOCKDEV_RO=0\nSCMI_BUS=present\nSELINUX_MODE=Enforcing\n",
            ),
            saving = false,
            missingFiles = null,
            error = null,
            onSave = {},
            onBack = {},
        )
    }
}

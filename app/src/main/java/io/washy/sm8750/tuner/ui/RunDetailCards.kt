package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.LoadRun
import io.washy.sm8750.tuner.PvcSample
import io.washy.sm8750.tuner.R
import io.washy.sm8750.tuner.StressSummary
import io.washy.sm8750.tuner.VoltageSourceKind

@Composable
internal fun RunKpiGrid(
    summary: StressSummary,
    run: LoadRun,
) {
    val voltageTone = when (summary.overallSource) {
        VoltageSourceKind.PVC_MEASURED -> Tone.POSITIVE
        VoltageSourceKind.MIXED -> Tone.INFO
        VoltageSourceKind.SCMI_MODEL, VoltageSourceKind.UNAVAILABLE -> Tone.NEUTRAL
    }
    val topology = run.config.topology
    val orderedClusters = summary.clusters.entries
        .sortedBy { (domain, _) -> topology.orderIndexForDomain(domain) }
    val clusterLabels = orderedClusters.associate { (domain, _) ->
        val spec = topology.clusterForDomain(domain)
        domain to if (topology.clusters.size <= 2) "P$domain" else clusterShortLabel(spec, domain)
    }
    val rmsSummary = orderedClusters.mapNotNull { (domain, cluster) ->
        cluster.rmsVoltageMv?.let { "${clusterLabels.getValue(domain)} ${decimal(it, 0)}mV" }
    }.joinToString(" · ")
    val avgFreqText = orderedClusters.joinToString(" · ") { (d, c) ->
        "${clusterLabels.getValue(d)} ${c.meanActiveMhz?.let { decimal(it, 0) } ?: "—"}"
    }
    val hasPmu = summary.clusters.values.any { it.meanActiveMhz != null }
    val meanBusy = summary.cores.map { it.busyPercent }.average()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile(
                label = stringResource(R.string.run_int_label),
                value = summary.totalIntGiops?.let { "${decimal(it, 2)} G" } ?: "—",
                subtitle = if (summary.totalIntGiops != null) "GIOPS" else stringResource(R.string.run_fp_only),
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                label = stringResource(R.string.run_fp_label),
                value = summary.totalFpGflops?.let { "${decimal(it, 2)} G" } ?: "—",
                subtitle = if (summary.totalFpGflops != null) "GFLOPS" else stringResource(R.string.run_int_only),
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricTile(
                label = stringResource(R.string.run_voltage_label),
                value = stringResource(summary.overallSource.labelRes),
                subtitle = rmsSummary.ifEmpty { stringResource(run.stats.pvcStatus.labelRes) },
                deltaText = if (run.stats.pvcSamples.isNotEmpty()) {
                    stringResource(R.string.run_pvc_levels, run.stats.pvcSamples.size)
                } else null,
                deltaTone = voltageTone,
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                label = stringResource(R.string.run_pmu_clock),
                value = avgFreqText.ifEmpty { "—" } + " MHz",
                subtitle = stringResource(R.string.run_avg_busy, decimal(meanBusy, 1)),
                deltaText = if (!hasPmu) null else if (summary.anyClockStretch) {
                    stringResource(R.string.run_clock_stretch)
                } else {
                    stringResource(R.string.run_clock_normal)
                },
                deltaTone = if (summary.anyClockStretch) Tone.DANGER else Tone.POSITIVE,
                modifier = Modifier.weight(1f),
            )
        }

        if (summary.anyClockStretch) {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = TunerThemeTokens.extended.dangerContainer) {
                Text(
                    stringResource(R.string.run_clock_stretch_warning),
                    Modifier.padding(10.dp),
                    color = TunerThemeTokens.extended.danger,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                )
            }
        }
    }
}

@Composable
internal fun RunTechnicalDetails(run: LoadRun) {
    val summary = run.summarizeStress()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.run_per_core),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                val topology = run.config.topology
                val orderedPolicies = run.stats.policies.entries
                    .sortedBy { (domain, _) -> topology.orderIndexForDomain(domain) }
                for ((domain, policy) in orderedPolicies) {
                    val c = summary.clusters[domain]
                    val target = run.config.targets[domain]
                    val restricted = target != null && policy.minLimit < target
                    val held = target != null && policy.lowestFloor == target && policy.highestFloor == target &&
                        policy.minLimit == target && policy.maxLimit == target
                    val targetText = if (target == null) "" else {
                        val outcome = when {
                            restricted -> stringResource(R.string.run_target_restricted)
                            held -> stringResource(R.string.run_target_held)
                            else -> stringResource(R.string.run_target_unlocked)
                        }
                        " · " + stringResource(R.string.run_target_suffix, mhzLabel(target), outcome)
                    }
                    val range = stringResource(
                        R.string.run_freq_range,
                        frequencyRangeLabel(policy.lowestFloor, policy.highestFloor),
                        frequencyRangeLabel(policy.minLimit, policy.maxLimit),
                    )
                    val clusterLabel = clusterTitle(topology.clusterForDomain(domain), domain)
                    Text(
                        stringResource(
                            R.string.run_cluster_avg_named,
                            clusterLabel,
                            decimal(c?.nominalWeightedMhz ?: policy.weightedAvgMhz),
                            targetText,
                        ),
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        range,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Row(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.run_col_core), Modifier.weight(0.55f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.run_col_clock), Modifier.weight(0.95f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.run_col_busy), Modifier.weight(0.8f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("INT", Modifier.weight(0.9f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("FP", Modifier.weight(0.9f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                summary.cores.forEach { c ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("C${c.core}", Modifier.weight(0.55f), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular())
                        Text(
                            (c.activeMhz?.let { "${decimal(it, 0)}" } ?: "—") + if (c.clockStretched) "!" else "",
                            Modifier.weight(0.95f),
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = if (c.clockStretched) TunerThemeTokens.extended.danger else MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.End,
                        )
                        Text("${decimal(c.busyPercent, 1)}%", Modifier.weight(0.8f), style = MaterialTheme.typography.bodySmall.tabular(), textAlign = TextAlign.End)
                        Text(c.intGiops?.let { "${decimal(it, 2)}G" } ?: "—", Modifier.weight(0.9f), style = MaterialTheme.typography.bodySmall.tabular(), textAlign = TextAlign.End)
                        Text(c.fpGflops?.let { "${decimal(it, 2)}G" } ?: "—", Modifier.weight(0.9f), style = MaterialTheme.typography.bodySmall.tabular(), textAlign = TextAlign.End)
                    }
                }
            }
        }

        if (run.stats.pvcSamples.isNotEmpty()) {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.run_pvc_card_title),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        StatusPill(stringResource(R.string.run_pvc_count, run.stats.pvcSamples.size), Tone.POSITIVE)
                    }
                    run.stats.pvcSamples.sortedWith(compareBy(PvcSample::domain, PvcSample::khz)).forEach { s ->
                        Text(
                            "PDP${s.domain} @ ${decimal(s.khz / 1000.0)} MHz → ${s.medianMv} mV (n=${s.count})",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                        )
                    }
                }
            }
        }
    }
}


internal fun mhzLabel(khz: Int): String = "${decimal(khz / 1000.0, 1)} MHz"

internal fun frequencyRangeLabel(lowKhz: Int, highKhz: Int): String =
    if (lowKhz == highKhz) mhzLabel(lowKhz)
    else "${decimal(lowKhz / 1000.0, 1)}–${mhzLabel(highKhz)}"

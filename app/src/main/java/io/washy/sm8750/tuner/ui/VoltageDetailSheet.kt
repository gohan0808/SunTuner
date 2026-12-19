package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.R

@Composable
internal fun VoltageDetailSheet(
    tables: List<VoltageTable>,
    selectedTable: VoltageTable,
    showPower: Boolean,
    onSelectDomain: (Int) -> Unit,
) {
    val comparison = !showPower && selectedTable.baseline.isNotEmpty()
    val maxListHeight = containerHeightFraction(0.56f)
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant
    val headerStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
    val cellStyle = MaterialTheme.typography.bodyMedium.tabular()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.voltage_sheet_title),
            style = MaterialTheme.typography.titleLarge,
        )
        if (tables.size > 1) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tables.forEach { t ->
                    FilterChip(
                        selected = t.domain == selectedTable.domain,
                        onClick = { onSelectDomain(t.domain) },
                        label = { Text(clusterTitle(t.cluster, t.domain)) },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.voltage_col_freq), Modifier.weight(1.2f), style = headerStyle, color = subtle)
            if (comparison) {
                Text(stringResource(R.string.voltage_col_stock), Modifier.weight(0.85f), style = headerStyle, color = subtle, textAlign = TextAlign.End)
                Text(stringResource(R.string.voltage_col_current), Modifier.weight(0.85f), style = headerStyle, color = subtle, textAlign = TextAlign.End)
                Text(stringResource(R.string.voltage_col_delta), Modifier.weight(0.9f), style = headerStyle, color = subtle, textAlign = TextAlign.End)
            } else {
                Text(
                    stringResource(if (showPower) R.string.voltage_col_power else R.string.voltage_col_voltage),
                    Modifier.weight(1f),
                    style = headerStyle,
                    color = subtle,
                    textAlign = TextAlign.End,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxListHeight),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(selectedTable.levels, key = { _, lvl -> lvl.khz }) { index, lvl ->
                val cur = lvl.millivolts
                val orig = selectedTable.baseline[lvl.khz]?.millivolts
                val delta = if (cur != null && orig != null) cur - orig else null
                val deltaColor = when {
                    delta == null -> subtle
                    delta < 0 -> TunerThemeTokens.extended.positive
                    delta > 0 -> TunerThemeTokens.extended.danger
                    else -> subtle
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = listSegmentShape(index, selectedTable.levels.size),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${decimal(lvl.khz / 1000.0, 0)} MHz",
                            modifier = Modifier.weight(1.2f),
                            style = cellStyle.copy(fontWeight = FontWeight.Medium),
                        )
                        if (comparison) {
                            Text(
                                text = orig?.toString() ?: "—",
                                modifier = Modifier.weight(0.85f),
                                style = cellStyle,
                                color = subtle,
                                textAlign = TextAlign.End,
                            )
                            Text(
                                text = cur?.toString() ?: "—",
                                modifier = Modifier.weight(0.85f),
                                style = cellStyle.copy(fontWeight = FontWeight.SemiBold),
                                textAlign = TextAlign.End,
                            )
                            Text(
                                text = delta?.takeIf { it != 0 }?.let { signed(it.toDouble(), 0) } ?: "—",
                                modifier = Modifier.weight(0.9f),
                                style = cellStyle.copy(fontWeight = if (delta != null && delta != 0) FontWeight.Bold else FontWeight.Normal),
                                color = deltaColor,
                                textAlign = TextAlign.End,
                            )
                        } else {
                            Text(
                                text = if (showPower) decimal(lvl.microwatts / 1000.0) else (cur?.let { "$it mV" } ?: "—"),
                                modifier = Modifier.weight(1f),
                                style = cellStyle.copy(fontWeight = FontWeight.SemiBold),
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                }
            }
        }
    }
}

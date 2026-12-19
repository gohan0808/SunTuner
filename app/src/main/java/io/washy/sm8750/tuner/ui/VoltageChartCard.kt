package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.ClusterRole
import io.washy.sm8750.tuner.Level
import io.washy.sm8750.tuner.R

private data class VoltagePoint(val khz: Int, val mv: Int)
private data class VoltageTrace(val domain: Int, val original: Boolean, val points: List<VoltagePoint>)

@Composable
internal fun voltageClusterColor(role: ClusterRole): Color = when (role) {
    ClusterRole.LITTLE -> MaterialTheme.colorScheme.primary
    ClusterRole.MID -> TunerThemeTokens.extended.info
    ClusterRole.BIG, ClusterRole.PRIME -> TunerThemeTokens.extended.warning
}

@Composable
internal fun VoltageChartCard(
    tables: List<VoltageTable>,
    estimated: Boolean,
    modifier: Modifier = Modifier,
) {
    val traces = remember(tables) {
        fun points(levels: Collection<Level>) = levels.mapNotNull { level ->
            level.millivolts?.let { VoltagePoint(level.khz, it) }
        }.sortedBy(VoltagePoint::khz)
        tables.flatMap { table ->
            listOf(
                VoltageTrace(table.domain, original = false, points(table.levels)),
                VoltageTrace(table.domain, original = true, points(table.baseline.values)),
            )
        }.filter { it.points.isNotEmpty() }
    }
    if (traces.isEmpty()) return

    val chartBackground = MaterialTheme.colorScheme.surfaceContainer
    val colors = tables.associate { it.domain to voltageClusterColor(it.role) }
    val traceColors = traces.associateWith { trace ->
        val tint = colors.getValue(trace.domain)
        if (trace.original) lerp(tint, chartBackground, 0.35f) else tint
    }
    val hasComparison = traces.any { it.original }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = chartBackground,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.voltage_chart_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (estimated) {
                    Text(
                        stringResource(R.string.voltage_chart_estimated),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            PlanChart(traceColors)

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (table in tables) {
                    ChartLegend(
                        label = clusterShortLabel(table.cluster, table.domain),
                        tint = colors.getValue(table.domain),
                        dashed = false,
                    )
                }
                if (hasComparison) {
                    ChartLegend(
                        label = stringResource(R.string.voltage_legend_stock),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        dashed = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlanChart(traceColors: Map<VoltageTrace, Color>) {
    val traces = remember(traceColors) { traceColors.keys.sortedByDescending(VoltageTrace::original) }
    val points = remember(traces) { traces.flatMap(VoltageTrace::points) }
    val lowKhz = points.minOf(VoltagePoint::khz)
    val highKhz = points.maxOf(VoltagePoint::khz)
    val lowMv = points.minOf(VoltagePoint::mv) / 50 * 50
    val highMv = ((points.maxOf(VoltagePoint::mv) + 49) / 50 * 50).coerceAtLeast(lowMv + 50)
    val midMv = (lowMv + highMv) / 2
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.tabular()
    val chartHeight = 136.dp
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.height(chartHeight), verticalArrangement = Arrangement.SpaceBetween) {
            Text("${decimal(highMv / 1000.0, 2)}V", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${decimal(midMv / 1000.0, 2)}V", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${decimal(lowMv / 1000.0, 2)}V", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            val chartDescription = stringResource(R.string.voltage_chart_description)
            Canvas(Modifier.fillMaxWidth().height(chartHeight).semantics {
                contentDescription = chartDescription
            }) {
                val inset = 4.dp.toPx()
                val width = (size.width - 2 * inset).coerceAtLeast(0f)
                val height = (size.height - 2 * inset).coerceAtLeast(0f)
                fun position(point: VoltagePoint) = Offset(
                    inset + width * if (highKhz == lowKhz) 0.5f else (point.khz - lowKhz).toFloat() / (highKhz - lowKhz),
                    inset + height * (highMv - point.mv).toFloat() / (highMv - lowMv),
                )

                for (line in 0..2) {
                    val y = inset + height * line / 2f
                    drawLine(gridColor, Offset(inset, y), Offset(inset + width, y), 1.dp.toPx())
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                for (trace in traces) {
                    val color = traceColors.getValue(trace)
                    val first = position(trace.points.first())
                    if (trace.points.size == 1) {
                        drawCircle(color, if (trace.original) 1.5.dp.toPx() else inset, first)
                        continue
                    }
                    val path = Path().apply {
                        moveTo(first.x, first.y)
                        for (index in 1 until trace.points.size) {
                            val point = position(trace.points[index])
                            lineTo(point.x, point.y)
                        }
                    }
                    drawPath(
                        path,
                        color,
                        style = Stroke(
                            width = if (trace.original) 1.75.dp.toPx() else 2.6.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                            pathEffect = if (trace.original) dash else null,
                        ),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = if (highKhz == lowKhz) Arrangement.Center else Arrangement.SpaceBetween,
            ) {
                Text(ghz(lowKhz), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (highKhz != lowKhz) Text(ghz(highKhz), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ChartLegend(label: String, tint: Color, dashed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(Modifier.width(16.dp).height(8.dp)) {
            drawLine(
                tint, Offset(0f, center.y), Offset(size.width, center.y),
                strokeWidth = if (dashed) 1.75.dp.toPx() else 2.5.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null,
            )
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun ghz(khz: Int): String = "${decimal(khz / 1_000_000.0, 2)} GHz"

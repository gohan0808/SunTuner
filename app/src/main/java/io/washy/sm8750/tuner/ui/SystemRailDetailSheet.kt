package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.CprCornerLevel
import io.washy.sm8750.tuner.CprRailTable
import io.washy.sm8750.tuner.R
import io.washy.sm8750.tuner.RailKey7State
import io.washy.sm8750.tuner.cornerMeaningRes
import io.washy.sm8750.tuner.cornerTag
import io.washy.sm8750.tuner.descriptorForRail
import io.washy.sm8750.tuner.formatRailDeltaSummary

@Composable
internal fun RailDetailSheet(
    rail: CprRailTable,
    key7State: RailKey7State,
) {
    val showComparison = key7State.showComparison
    val desc = remember(rail.id, rail.rawName) { descriptorForRail(rail.id, rail.rawName) }
    val warnAccent = showComparison && desc.highlightRisk && rail.affectedLevels > 0
    val maxHeight = containerHeightFraction(0.78f)
    val accent = if (warnAccent) TunerThemeTokens.extended.warning else MaterialTheme.colorScheme.primary

    val stateLabel = when (key7State) {
        RailKey7State.ACTIVE -> stringResource(R.string.rails_sheet_state_active)
        RailKey7State.LOADED -> stringResource(R.string.rails_state_loaded)
        RailKey7State.INFERRED -> stringResource(R.string.rails_state_inferred)
        RailKey7State.UNCONFIRMED -> stringResource(R.string.rails_state_unconfirmed)
        RailKey7State.PENDING_REBOOT -> stringResource(R.string.rails_sheet_state_pending)
        RailKey7State.STOCK -> stringResource(R.string.rails_sheet_state_stock)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = desc.code,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(desc.titleRes),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showComparison) {
                val pillText = when {
                    rail.affectedLevels == 0 -> stringResource(R.string.rails_badge_no_change)
                    else -> formatRailDeltaSummary(rail, includeUnit = true)
                }
                val pillTone = when {
                    rail.affectedLevels == 0 -> Tone.NEUTRAL
                    rail.hasVoltageIncrease -> Tone.DANGER
                    warnAccent -> Tone.WARNING
                    else -> Tone.POSITIVE
                }
                StatusPill(text = pillText, tone = pillTone)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(desc.meaningRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.rails_sheet_meta_with_state,
                    stateLabel,
                    rail.levels.size,
                    stringResource(if (rail.isClosedLoop) R.string.rails_badge_closed_loop else R.string.rails_badge_open_loop),
                    stringResource(when {
                        rail.fromSmem -> R.string.rails_smem
                        rail.hasAgingSensor -> R.string.rails_badge_aging
                        else -> R.string.rails_badge_exact
                    }),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        RailVoltageChart(
            levels = rail.levels,
            showComparison = showComparison,
            accent = accent,
        )

        RailLevelTable(
            rail = rail,
            showComparison = showComparison,
            highlightRisk = warnAccent,
        )

        val hasFloorDiff = if (showComparison) rail.hasFloorDifference else rail.hasStockFloorDifference
        if (rail.isClosedLoop && hasFloorDiff) {
            Text(
                text = stringResource(R.string.rails_closed_loop_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        desc.detailNoteRes?.let { noteRes ->
            Text(
                text = stringResource(noteRes),
                style = MaterialTheme.typography.bodySmall,
                color = if (warnAccent) TunerThemeTokens.extended.warning else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RailVoltageChart(
    levels: List<CprCornerLevel>,
    showComparison: Boolean,
    accent: Color,
) {
    if (levels.size < 2) return
    val chartBg = MaterialTheme.colorScheme.surfaceContainer
    val stockColor = lerp(accent, chartBg, 0.38f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.tabular()
    val allMv = remember(levels, showComparison) {
        if (showComparison) levels.flatMap { listOf(it.stockHiMv, it.key7HiMv) }
        else levels.map { it.stockHiMv }
    }
    val lowMv = (allMv.min() / 50) * 50
    val highMv = (((allMv.max() + 49) / 50) * 50).coerceAtLeast(lowMv + 50)
    val midMv = (lowMv + highMv) / 2
    val chartDesc = stringResource(R.string.rails_chart_desc)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = chartBg,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.height(104.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("${decimal(highMv / 1000.0, 2)}V", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${decimal(midMv / 1000.0, 2)}V", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${decimal(lowMv / 1000.0, 2)}V", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(104.dp)
                        .semantics { contentDescription = chartDesc },
                ) {
                    val inset = 5.dp.toPx()
                    val w = (size.width - 2 * inset).coerceAtLeast(1f)
                    val h = (size.height - 2 * inset).coerceAtLeast(1f)
                    val bottomY = inset + h
                    val n = levels.size

                    for (g in 0..2) {
                        val y = inset + h * g / 2f
                        drawLine(gridColor, Offset(inset, y), Offset(inset + w, y), 1.dp.toPx())
                    }

                    fun pt(idx: Int, mv: Int): Offset {
                        val x = inset + w * idx.toFloat() / (n - 1).coerceAtLeast(1)
                        val y = inset + h * (highMv - mv).toFloat() / (highMv - lowMv).coerceAtLeast(1)
                        return Offset(x, y)
                    }

                    val primaryPath = Path()
                    val fillPath = Path()
                    val stockPath = Path()
                    levels.forEachIndexed { idx, lvl ->
                        val pStock = pt(idx, lvl.stockHiMv)
                        val pMain = pt(idx, if (showComparison) lvl.key7HiMv else lvl.stockHiMv)
                        if (idx == 0) {
                            stockPath.moveTo(pStock.x, pStock.y)
                            primaryPath.moveTo(pMain.x, pMain.y)
                            fillPath.moveTo(pMain.x, bottomY)
                            fillPath.lineTo(pMain.x, pMain.y)
                        } else {
                            stockPath.lineTo(pStock.x, pStock.y)
                            primaryPath.lineTo(pMain.x, pMain.y)
                            fillPath.lineTo(pMain.x, pMain.y)
                        }
                        if (idx == n - 1) {
                            fillPath.lineTo(pMain.x, bottomY)
                            fillPath.close()
                        }
                    }

                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(accent.copy(alpha = 0.14f), accent.copy(alpha = 0.0f)),
                            startY = inset,
                            endY = bottomY,
                        ),
                    )

                    if (showComparison) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                        drawPath(
                            path = stockPath,
                            color = stockColor,
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash),
                        )
                    }
                    drawPath(
                        path = primaryPath,
                        color = accent,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )

                    if (showComparison) {
                        val dotRadius = 2.8.dp.toPx()
                        levels.forEachIndexed { idx, lvl ->
                            if (lvl.deltaHiMv != 0) {
                                drawCircle(color = accent, radius = dotRadius, center = pt(idx, lvl.key7HiMv))
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${cornerTag(levels.first())} → ${cornerTag(levels.last())}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showComparison) {
                        RailLegend(stringResource(R.string.rails_legend_stock), stockColor, dashed = true)
                        RailLegend(stringResource(R.string.rails_legend_undervolt), accent, dashed = false)
                    } else {
                        RailLegend(stringResource(R.string.rails_legend_stock), accent, dashed = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun RailLegend(label: String, color: Color, dashed: Boolean) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.width(16.dp).height(6.dp)) {
            val y = size.height / 2f
            drawLine(
                color = color,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null,
            )
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RailLevelTable(
    rail: CprRailTable,
    showComparison: Boolean,
    highlightRisk: Boolean,
) {
    val headerStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
    val cellStyle = MaterialTheme.typography.bodyMedium.tabular()
    val subtleColor = MaterialTheme.colorScheme.onSurfaceVariant
    val ext = TunerThemeTokens.extended
    val orderedLevels = remember(rail.levels) { rail.levels.asReversed() }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showComparison) {
                Text(stringResource(R.string.rails_col_level), Modifier.weight(1.65f), style = headerStyle, color = subtleColor)
                Text(stringResource(R.string.rails_col_stock), Modifier.weight(0.85f), style = headerStyle, color = subtleColor, textAlign = TextAlign.End)
                Text(
                    stringResource(R.string.rails_col_undervolt),
                    Modifier.weight(0.85f),
                    style = headerStyle,
                    color = subtleColor,
                    textAlign = TextAlign.End,
                )
                Text(stringResource(R.string.rails_col_delta), Modifier.weight(0.95f), style = headerStyle, color = subtleColor, textAlign = TextAlign.End)
            } else {
                Text(stringResource(R.string.rails_col_level), Modifier.weight(1f), style = headerStyle, color = subtleColor)
                Text(stringResource(R.string.voltage_col_voltage), Modifier.weight(0.9f), style = headerStyle, color = subtleColor, textAlign = TextAlign.End)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        orderedLevels.forEachIndexed { rowIdx, level ->
            val shape = listSegmentShape(rowIdx, orderedLevels.size)

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showComparison) {
                        val delta = level.deltaHiMv
                        val deltaText = when {
                            delta < 0 -> "$delta mV"
                            delta > 0 -> "+$delta mV"
                            else -> "—"
                        }
                        val deltaColor = when {
                            delta < 0 && highlightRisk -> ext.warning
                            delta < 0 -> ext.positive
                            delta > 0 -> ext.danger
                            else -> subtleColor
                        }
                        Column(Modifier.weight(1.65f)) {
                            Text(
                                text = stringResource(cornerMeaningRes(level)),
                                style = cellStyle.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = cornerTag(level),
                                style = MaterialTheme.typography.labelSmall,
                                color = subtleColor,
                                maxLines = 1,
                            )
                        }
                        Column(Modifier.weight(0.85f), horizontalAlignment = Alignment.End) {
                            Text("${level.stockHiMv}", style = cellStyle, color = subtleColor)
                            if (rail.isClosedLoop && level.stockLoMv != level.stockHiMv) {
                                Text(
                                    stringResource(R.string.rails_floor_hint, level.stockLoMv),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = subtleColor,
                                )
                            }
                        }
                        Column(Modifier.weight(0.85f), horizontalAlignment = Alignment.End) {
                            Text(
                                text = "${level.key7HiMv}",
                                style = cellStyle.copy(fontWeight = if (delta != 0) FontWeight.SemiBold else FontWeight.Normal),
                            )
                            if (rail.isClosedLoop && level.key7LoMv != level.key7HiMv) {
                                Text(
                                    stringResource(R.string.rails_floor_hint, level.key7LoMv),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = subtleColor,
                                )
                            }
                        }
                        Text(
                            text = deltaText,
                            modifier = Modifier.weight(0.95f),
                            style = cellStyle.copy(fontWeight = if (delta != 0) FontWeight.Bold else FontWeight.Normal),
                            color = deltaColor,
                            textAlign = TextAlign.End,
                        )
                    } else {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(cornerMeaningRes(level)),
                                style = cellStyle.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = cornerTag(level),
                                style = MaterialTheme.typography.labelSmall,
                                color = subtleColor,
                                maxLines = 1,
                            )
                        }
                        Column(Modifier.weight(0.9f), horizontalAlignment = Alignment.End) {
                            Text(
                                text = "${level.stockHiMv} mV",
                                style = cellStyle.copy(fontWeight = FontWeight.SemiBold),
                            )
                            if (rail.isClosedLoop && level.stockLoMv != level.stockHiMv) {
                                Text(
                                    stringResource(R.string.rails_floor_hint, level.stockLoMv),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = subtleColor,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

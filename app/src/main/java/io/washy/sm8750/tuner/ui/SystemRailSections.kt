package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.CprRailTable
import io.washy.sm8750.tuner.CprRailUiState
import io.washy.sm8750.tuner.R
import io.washy.sm8750.tuner.RailCategory
import io.washy.sm8750.tuner.RailKey7State
import io.washy.sm8750.tuner.descriptorForRail
import io.washy.sm8750.tuner.formatRailDeltaSummary

private val OrderedRailGroups = listOf(
    RailCategory.MEMORY_BUS to R.string.rails_cat_memory_bus,
    RailCategory.GPU to R.string.rails_cat_gpu,
    RailCategory.MEDIA_AI to R.string.rails_cat_media_ai,
    RailCategory.MODEM_LPI to R.string.rails_cat_modem_lpi,
)

internal fun LazyListScope.systemRailSections(
    cprRails: CprRailUiState,
    key7State: RailKey7State,
    showErrors: Boolean,
    onSelectRail: (Int) -> Unit,
) {
    val overview = cprRails.overview
    val showComparison = key7State.showComparison

    if (overview == null) {
        if (cprRails.loading) {
            item(key = "rails_loading") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ExpressiveLoadingIndicator(Modifier.size(22.dp))
                        Text(
                            text = stringResource(R.string.rails_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else if (showErrors && cprRails.error != null) {
            item(key = "rails_error") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = TunerThemeTokens.extended.dangerContainer,
                ) {
                    Text(
                        text = cprRails.error,
                        modifier = Modifier.padding(14.dp),
                        color = TunerThemeTokens.extended.danger,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        return
    }

    val grouped = OrderedRailGroups.mapNotNull { (cat, titleRes) ->
        val items = overview.rails.filter { descriptorForRail(it.id, it.rawName).category == cat }
        if (items.isEmpty()) null else Triple(cat, titleRes, items)
    }

    item(key = "rails_header") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider(
                modifier = Modifier.padding(top = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.rails_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                val (pillText, pillTone) = when (key7State) {
                    RailKey7State.ACTIVE -> stringResource(
                        R.string.rails_pill_active,
                        overview.affectedRailCount,
                        overview.rails.size,
                    ) to Tone.POSITIVE
                    RailKey7State.LOADED -> stringResource(R.string.rails_state_loaded) to Tone.WARNING
                    RailKey7State.INFERRED -> stringResource(R.string.rails_state_inferred) to Tone.WARNING
                    RailKey7State.UNCONFIRMED -> stringResource(R.string.rails_state_unconfirmed) to Tone.WARNING
                    RailKey7State.PENDING_REBOOT -> stringResource(R.string.rails_pill_pending) to Tone.WARNING
                    RailKey7State.STOCK -> stringResource(R.string.rails_pill_stock, overview.rails.size) to Tone.NEUTRAL
                }
                StatusPill(text = pillText, tone = pillTone)
            }
        }
    }

    for ((cat, titleRes, rails) in grouped) {
        item(key = "rails_group_${cat.name}") {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                GroupSectionLabel(stringResource(titleRes))
                rails.forEachIndexed { index, rail ->
                    RailListRow(
                        rail = rail,
                        showComparison = showComparison,
                        shape = listSegmentShape(index, rails.size),
                        onClick = { onSelectRail(rail.id) },
                    )
                }
            }
        }
    }

    item(key = "rails_footer") {
        val footer = when {
            overview.rails.any { it.fromSmem } -> R.string.rails_smem_footer
            showComparison -> R.string.rails_info_footer
            else -> R.string.rails_info_footer_stock
        }
        Text(
            text = stringResource(footer),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RailListRow(
    rail: CprRailTable,
    showComparison: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    val desc = remember(rail.id, rail.rawName) { descriptorForRail(rail.id, rail.rawName) }
    val warnAccent = showComparison && desc.highlightRisk && rail.affectedLevels > 0
    val ext = TunerThemeTokens.extended

    val trailingText = when {
        !showComparison ->
            if (rail.minStockMv == rail.maxStockMv) "${rail.minStockMv} mV"
            else stringResource(R.string.voltage_range_mv, rail.minStockMv, rail.maxStockMv)
        rail.affectedLevels == 0 -> stringResource(R.string.rails_no_change_short)
        else -> formatRailDeltaSummary(rail, includeUnit = false)
    }

    val trailingColor = when {
        !showComparison -> MaterialTheme.colorScheme.onSurface
        rail.affectedLevels == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
        rail.hasVoltageIncrease -> ext.danger
        warnAccent -> ext.warning
        else -> ext.positive
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = desc.code,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(desc.titleRes),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(if (rail.fromSmem) R.string.rails_smem else desc.shortMeaningRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Text(
                text = trailingText,
                style = MaterialTheme.typography.bodyMedium.tabular().copy(
                    fontWeight = if (showComparison && rail.affectedLevels > 0) FontWeight.Bold else FontWeight.Medium,
                ),
                color = trailingColor,
                maxLines = 1,
            )
            SymbolIcon(TunerSymbol.NEXT, Modifier.size(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

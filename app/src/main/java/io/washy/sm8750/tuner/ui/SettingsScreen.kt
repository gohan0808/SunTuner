package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.AppLanguage
import io.washy.sm8750.tuner.R
import io.washy.sm8750.tuner.SUN_TUNER_REPOSITORY
import io.washy.sm8750.tuner.UpdateState

@Composable
internal fun SettingsScreen(
    themeMode: ThemeMode,
    accent: ThemeAccent,
    dark: Boolean,
    language: AppLanguage,
    onThemeModeChange: (ThemeMode) -> Unit,
    onAccentChange: (ThemeAccent) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    versionName: String,
    updateState: UpdateState,
    onCheckUpdate: () -> Unit,
    onDismissUpdate: (UpdateState.Available) -> Unit,
    onDownloadUpdate: (UpdateState.Available) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (updateState is UpdateState.Available) {
        AvailableUpdateDialog(updateState, { onDismissUpdate(updateState) }, { onDownloadUpdate(updateState) })
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeading(stringResource(R.string.settings_title))
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                GroupSectionLabel(stringResource(R.string.settings_section_appearance))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = listSegmentShape(0, 2),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.settings_theme_mode), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in ThemeMode.entries) {
                                FilterChip(
                                    selected = option == themeMode,
                                    onClick = { onThemeModeChange(option) },
                                    label = { Text(stringResource(option.labelRes)) },
                                )
                            }
                        }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = listSegmentShape(1, 2),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.settings_accent_color), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in ThemeAccent.entries) {
                                FilterChip(
                                    selected = option == accent,
                                    onClick = { onAccentChange(option) },
                                    label = { Text(stringResource(option.labelRes)) },
                                    leadingIcon = {
                                        Box(Modifier.size(14.dp).background(option.swatch(dark), CircleShape))
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                GroupSectionLabel(stringResource(R.string.settings_section_general))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in AppLanguage.entries) {
                                val label = option.nativeName ?: stringResource(R.string.language_system)
                                FilterChip(
                                    selected = option == language,
                                    onClick = { onLanguageChange(option) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                GroupSectionLabel(stringResource(R.string.settings_section_about))
                AboutSection(versionName, updateState, onCheckUpdate, onOpenUrl)
            }
        }
    }
}

@Composable
private fun AboutSection(
    versionName: String,
    updateState: UpdateState,
    onCheckUpdate: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val checking = updateState == UpdateState.Checking

    Surface(
        modifier = Modifier.fillMaxWidth(),
        onClick = { onOpenUrl(SUN_TUNER_REPOSITORY) },
        shape = listSegmentShape(0, 2),
        color = colors.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("GitHub", style = typography.titleSmall)
                Text(SUN_TUNER_REPOSITORY, style = typography.bodySmall, color = colors.onSurfaceVariant)
            }
            SymbolIcon(TunerSymbol.NEXT, Modifier.size(18.dp), color = colors.onSurfaceVariant)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = listSegmentShape(1, 2),
        color = colors.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FilledTonalButton(
                onClick = onCheckUpdate,
                enabled = updateState == UpdateState.Idle,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                if (checking || updateState == UpdateState.StartingDownload) {
                    ExpressiveLoadingIndicator(Modifier.padding(end = 8.dp).size(18.dp))
                }
                Text(
                    when (updateState) {
                        UpdateState.Checking -> stringResource(R.string.settings_checking_update)
                        UpdateState.StartingDownload -> stringResource(R.string.settings_starting_download)
                        else -> stringResource(R.string.settings_check_update)
                    },
                )
            }
            Text(
                stringResource(R.string.settings_version, versionName),
                style = typography.labelSmall.tabular(),
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AvailableUpdateDialog(update: UpdateState.Available, onDismiss: () -> Unit, onDownload: () -> Unit) {
    val notes = remember(update.notes) {
        update.notes.lineSequence()
            .map { it.removePrefix("## ").replace(Regex("^- "), "• ") }
            .joinToString("\n").trim()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_available_title, update.version)) },
        text = if (notes.isBlank()) null else {
            { Text(notes, Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) }
        },
        confirmButton = { TextButton(onClick = onDownload) { Text(stringResource(R.string.update_download)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_later)) } },
    )
}

@Preview(showBackground = true)
@Composable
private fun SettingsScreenPreview() {
    TunerTheme {
        SettingsScreen(
            themeMode = ThemeMode.SYSTEM,
            accent = ThemeAccent.INDIGO,
            dark = false,
            language = AppLanguage.SYSTEM,
            onThemeModeChange = {},
            onAccentChange = {},
            onLanguageChange = {},
            versionName = "0.6.0beta",
            updateState = UpdateState.Idle,
            onCheckUpdate = {},
            onDismissUpdate = {},
            onDownloadUpdate = {},
            onOpenUrl = {},
        )
    }
}

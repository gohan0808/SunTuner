package io.washy.sm8750.tuner

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.washy.sm8750.tuner.ui.BenchmarkScreen
import io.washy.sm8750.tuner.ui.CompatibilityScreen
import io.washy.sm8750.tuner.ui.CrashLogScreen
import io.washy.sm8750.tuner.ui.ExpressiveLoadingIndicator
import io.washy.sm8750.tuner.ui.SettingsScreen
import io.washy.sm8750.tuner.ui.ThemeAccent
import io.washy.sm8750.tuner.ui.ThemeMode
import io.washy.sm8750.tuner.ui.TunerTheme
import io.washy.sm8750.tuner.ui.TunerThemeTokens
import io.washy.sm8750.tuner.ui.VoltageScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[TunerViewModel::class.java] }
    private val updates by lazy { ViewModelProvider(this)[AppUpdatesViewModel::class.java] }
    private val installedVersion by lazy { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrapForActivity(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                updates.pending.collectLatest { download ->
                    if (download == null) return@collectLatest
                    val apk = updates.awaitInstaller(download) ?: return@collectLatest
                    if (!updates.markInstallerOffered(download)) return@collectLatest
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(apk, APK_MIME_TYPE)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(this@MainActivity, getString(R.string.error_open_installer), Toast.LENGTH_SHORT).show()
                    } catch (_: SecurityException) {
                        Toast.makeText(this@MainActivity, getString(R.string.error_open_installer), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        setContent {
            val preferences = remember { getSharedPreferences("appearance", MODE_PRIVATE) }
            var themeMode by remember {
                val name = preferences.getString("theme_mode", null)
                mutableStateOf(ThemeMode.entries.firstOrNull { it.name == name } ?: ThemeMode.SYSTEM)
            }
            var accent by remember {
                val name = preferences.getString("theme_accent", null)
                mutableStateOf(ThemeAccent.entries.firstOrNull { it.name == name } ?: ThemeAccent.INDIGO)
            }
            var language by remember { mutableStateOf(AppLocales.current(this@MainActivity)) }
            val dark = themeMode.isDark()
            SideEffect {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !dark
                bars.isAppearanceLightNavigationBars = !dark
            }
            val state by model.state.collectAsStateWithLifecycle()
            val updateState by updates.state.collectAsStateWithLifecycle()
            LaunchedEffect(updateState) {
                val message = updateState as? UpdateState.Message ?: return@LaunchedEffect
                Toast.makeText(this@MainActivity, getString(message.textRes), Toast.LENGTH_SHORT).show()
                updates.dismiss(message)
            }
            val diagnosticsPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/zip"),
            ) { uri -> uri?.let(model::exportDiagnostics) }
            val cdtLogPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("text/plain"),
            ) { uri -> uri?.let(model::exportCdtFailureLog) }
            val cdtBackupPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/octet-stream"),
            ) { uri -> uri?.let(model::backupCdt) }
            val cdtBuiltExportPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/octet-stream"),
            ) { uri -> uri?.let(model::exportBuiltCdt) }
            val cdtRestorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                uri?.let { model.restoreCdt(source = it) }
            }
            LaunchedEffect(state.operation) {
                if (state.operation == Operation.LOADING ||
                    state.operation == Operation.WRITING_CDT
                ) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            TunerTheme(dark = dark, accent = accent) {
                TunerApp(
                    state = state,
                    onRefresh = model::refresh,
                    onCheckCompatibility = model::checkCompatibility,
                    onExportDiagnostics = {
                        val modelName = android.os.Build.MODEL.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
                        diagnosticsPicker.launch("SunTuner-$modelName-diagnostics.zip")
                    },
                    onDismissDiagnosticsResult = model::dismissDiagnosticsResult,
                    onExportCdtFailureLog = {
                        val modelName = android.os.Build.MODEL.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
                        cdtLogPicker.launch("SunTuner-$modelName-CDT-failure.txt")
                    },
                    onDismissCdtLogExportResult = model::dismissCdtLogExportResult,
                    onBackupCdt = {
                        val modelName = android.os.Build.MODEL.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
                        cdtBackupPicker.launch("SunTuner-$modelName-CDT.img")
                    },
                    onDismissCdtBackupResult = model::dismissCdtBackupResult,
                    onExportBuiltCdt = {
                        val modelName = android.os.Build.MODEL.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
                        cdtBuiltExportPicker.launch("SunTuner-$modelName-CDT-Key7.img")
                    },
                    onDismissCdtWriteFailurePrompt = model::dismissCdtWriteFailurePrompt,
                    onEnableCdt = model::enableCdt,
                    onRestoreCdt = { model.restoreCdt(fallbackClean = false) },
                    onRestoreCdtFromFile = { cdtRestorePicker.launch(arrayOf("*/*")) },
                    onRestoreFallbackClean = { model.restoreCdt(fallbackClean = true) },
                    onDismissRestoreNoBackup = model::dismissRestoreNoBackup,
                    onRebootNow = model::rebootNow,
                    onDismissReboot = model::dismissRebootPrompt,
                    onPreset = model::applyPreset,
                    onCore = model::toggleCore,
                    onThreads = model::setThreads,
                    onDuration = model::setDuration,
                    onMode = model::setFrequencyMode,
                    onWorkload = model::setWorkload,
                    onFrequency = model::setFixedFrequency,
                    onStart = model::startLoad,
                    onStop = model::stopLoad,
                    crashLogContent = {
                        val logs by model.crashLogState.collectAsStateWithLifecycle()
                        LaunchedEffect(Unit) { model.refreshCrashLogs() }
                        CrashLogScreen(logs, model::refreshCrashLogs, model::deleteCrashLogs, model::exportCrashLog)
                    },
                    settingsContent = {
                        val uriHandler = LocalUriHandler.current
                        SettingsScreen(
                            themeMode = themeMode,
                            accent = accent,
                            dark = dark,
                            language = language,
                            onThemeModeChange = {
                                themeMode = it
                                preferences.edit { putString("theme_mode", it.name) }
                            },
                            onAccentChange = {
                                accent = it
                                preferences.edit { putString("theme_accent", it.name) }
                            },
                            onLanguageChange = { selected ->
                                language = selected
                                AppLocales.apply(this@MainActivity, selected)
                            },
                            versionName = installedVersion,
                            updateState = updateState,
                            onCheckUpdate = { updates.check(installedVersion) },
                            onDismissUpdate = updates::dismiss,
                            onDownloadUpdate = updates::download,
                            onOpenUrl = { url ->
                                try {
                                    uriHandler.openUri(url)
                                } catch (_: IllegalArgumentException) {
                                    Toast.makeText(this@MainActivity, getString(R.string.error_open_url), Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    },
                )
            }
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.stopLoad()
        super.onStop()
    }
}

@Composable
private fun TunerApp(
    state: ScreenState,
    onRefresh: () -> Unit,
    onCheckCompatibility: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onDismissDiagnosticsResult: () -> Unit,
    onExportCdtFailureLog: () -> Unit,
    onDismissCdtLogExportResult: () -> Unit,
    onBackupCdt: () -> Unit,
    onDismissCdtBackupResult: () -> Unit,
    onExportBuiltCdt: () -> Unit,
    onDismissCdtWriteFailurePrompt: () -> Unit,
    onEnableCdt: () -> Unit,
    onRestoreCdt: () -> Unit,
    onRestoreCdtFromFile: () -> Unit,
    onRestoreFallbackClean: () -> Unit,
    onDismissRestoreNoBackup: () -> Unit,
    onRebootNow: () -> Unit,
    onDismissReboot: () -> Unit,
    onPreset: (Set<Int>) -> Unit,
    onCore: (Int) -> Unit,
    onThreads: (String) -> Unit,
    onDuration: (Int) -> Unit,
    onMode: (FrequencyMode) -> Unit,
    onWorkload: (WorkloadKind) -> Unit,
    onFrequency: (Int, Int) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    crashLogContent: @Composable () -> Unit = {},
    settingsContent: @Composable () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }

    state.compatibilityReport?.let { report ->
        CompatibilityScreen(
            report = report,
            saving = state.operation != null,
            missingFiles = state.diagnosticMissingFiles,
            error = state.error,
            onSave = onExportDiagnostics,
            onBack = onDismissDiagnosticsResult,
        )
        return
    }

    if (state.cdtLogExportComplete) {
        AlertDialog(
            onDismissRequest = onDismissCdtLogExportResult,
            title = { Text(stringResource(R.string.cdt_log_saved_title)) },
            text = { Text(stringResource(R.string.cdt_log_saved_body)) },
            confirmButton = {
                TextButton(onClick = onDismissCdtLogExportResult) { Text(stringResource(R.string.action_done)) }
            },
        )
    }

    state.cdtWriteFailurePrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = onDismissCdtWriteFailurePrompt,
            title = { Text(stringResource(R.string.cdt_write_failed_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(prompt.reason.messageRes))
                    Text(stringResource(R.string.cdt_write_failed_untouched))
                    Text(stringResource(R.string.cdt_write_failed_guidance))
                }
            },
            confirmButton = {
                Button(onClick = {
                    onDismissCdtWriteFailurePrompt()
                    onExportBuiltCdt()
                }) { Text(stringResource(R.string.cdt_download_built)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissCdtWriteFailurePrompt) { Text(stringResource(R.string.action_close)) }
            },
        )
    }

    state.cdtBackupResult?.let { result ->
        val built = result.kind == CdtImageExportKind.BUILT_ENABLED
        AlertDialog(
            onDismissRequest = onDismissCdtBackupResult,
            title = { Text(stringResource(if (built) R.string.cdt_built_saved_title else R.string.cdt_backup_saved_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (built) R.string.cdt_built_saved_body else R.string.cdt_backup_saved_body))
                    result.displayName?.let { Text(it, fontWeight = FontWeight.Bold) }
                    Text("SHA-256:\n${result.sha256}", style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissCdtBackupResult) { Text(stringResource(R.string.action_done)) }
            },
        )
    }

    state.rebootPrompt?.let { prompt ->
        val enabled = prompt == RebootPrompt.ENABLED_CDT
        AlertDialog(
            onDismissRequest = onDismissReboot,
            title = { Text(stringResource(if (enabled) R.string.cdt_reboot_enabled_title else R.string.cdt_reboot_restored_title)) },
            text = { Text(stringResource(if (enabled) R.string.cdt_reboot_enabled_body else R.string.cdt_reboot_restored_body)) },
            confirmButton = { Button(onClick = onRebootNow) { Text(stringResource(R.string.action_reboot_now)) } },
            dismissButton = { TextButton(onClick = onDismissReboot) { Text(stringResource(R.string.action_reboot_later)) } },
        )
    }

    if (state.pendingRestoreNoBackup) {
        AlertDialog(
            onDismissRequest = onDismissRestoreNoBackup,
            title = { Text(stringResource(R.string.cdt_no_backup_title)) },
            text = { Text(stringResource(R.string.cdt_no_backup_body)) },
            confirmButton = { Button(onClick = onRestoreFallbackClean) { Text(stringResource(R.string.action_confirm_clean)) } },
            dismissButton = { TextButton(onClick = onDismissRestoreNoBackup) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    Scaffold(
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 0.dp,
            ) {
                val voltageLabel = stringResource(R.string.nav_voltage)
                val benchmarkLabel = stringResource(R.string.nav_benchmark)
                val logsLabel = stringResource(R.string.nav_logs)
                val settingsLabel = stringResource(R.string.nav_settings)
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    alwaysShowLabel = false,
                    icon = { NavIcon(voltageLabel) { VoltageNavIcon() } },
                    label = { Text(voltageLabel) },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    alwaysShowLabel = false,
                    icon = { NavIcon(benchmarkLabel) { BenchmarkNavIcon() } },
                    label = { Text(benchmarkLabel) },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    alwaysShowLabel = false,
                    icon = { NavIcon(logsLabel) { CrashLogNavIcon() } },
                    label = { Text(logsLabel) },
                )
                NavigationBarItem(
                    selected = tab == 3,
                    onClick = { tab = 3 },
                    alwaysShowLabel = false,
                    icon = { NavIcon(settingsLabel) { SettingsNavIcon() } },
                    label = { Text(settingsLabel) },
                )
            }
        },
    ) { padding ->
        if (tab == 2 || tab == 3) {
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (tab == 2) crashLogContent() else settingsContent()
            }
            return@Scaffold
        }
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                state.error?.let { err ->
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        color = TunerThemeTokens.extended.dangerContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                err,
                                color = TunerThemeTokens.extended.danger,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (state.cdtBuiltExportBootId != null || state.cdtFailureFeedback) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (state.cdtBuiltExportBootId != null) {
                                        TextButton(
                                            onClick = onExportBuiltCdt,
                                            enabled = state.operation == null,
                                        ) { Text(stringResource(R.string.cdt_download_built)) }
                                    }
                                    if (state.cdtFailureFeedback) {
                                        TextButton(
                                            onClick = onExportCdtFailureLog,
                                            enabled = state.operation == null,
                                        ) { Text(stringResource(R.string.cdt_export_failure_log)) }
                                    }
                                }
                            }
                        }
                    }
                }
                if (tab == 0 && state.hasCdtFailureLog && !state.cdtFailureFeedback) {
                    TextButton(
                        onClick = onExportCdtFailureLog,
                        enabled = state.operation == null,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) { Text(stringResource(R.string.cdt_export_last_failure_log)) }
                }
                Box(Modifier.weight(1f)) {
                    if (tab == 0) {
                        VoltageScreen(
                            state = state,
                            onRefresh = onRefresh,
                            onCheckCompatibility = onCheckCompatibility,
                            onBackupCdt = onBackupCdt,
                            onEnableCdt = onEnableCdt,
                            onRestoreCdt = onRestoreCdt,
                            onRestoreCdtFromFile = onRestoreCdtFromFile,
                            onRebootNow = onRebootNow,
                        )
                    } else {
                        BenchmarkScreen(
                            state = state,
                            onPreset = onPreset,
                            onCore = onCore,
                            onThreads = onThreads,
                            onDuration = onDuration,
                            onMode = onMode,
                            onWorkload = onWorkload,
                            onFrequency = onFrequency,
                            onStart = onStart,
                            onStop = onStop,
                        )
                    }
                }
            }
            val operation = state.operation
            if (operation != null && operation != Operation.LOADING &&
                (tab != 0 || operation != Operation.READING)
            ) {
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 3.dp,
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ExpressiveLoadingIndicator(Modifier.size(28.dp))
                        state.status?.let { status ->
                            Text(status, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoltageNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.56f, h * 0.08f)
            lineTo(w * 0.22f, h * 0.54f)
            lineTo(w * 0.48f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.92f)
            lineTo(w * 0.78f, h * 0.46f)
            lineTo(w * 0.52f, h * 0.46f)
            close()
        }
        drawPath(path, color = tint, style = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun BenchmarkNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.22f, h * 0.22f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            style = stroke,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.37f, h * 0.37f),
            size = Size(w * 0.26f, h * 0.26f),
            cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
            style = stroke,
        )
        val pins = listOf(0.36f, 0.50f, 0.64f)
        pins.forEach { p ->
            drawLine(tint, Offset(w * p, h * 0.08f), Offset(w * p, h * 0.22f), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * p, h * 0.78f), Offset(w * p, h * 0.92f), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * 0.08f, h * p), Offset(w * 0.22f, h * p), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * 0.78f, h * p), Offset(w * 0.92f, h * p), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun CrashLogNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.22f, h * 0.12f),
            size = Size(w * 0.56f, h * 0.76f),
            cornerRadius = CornerRadius(w * 0.08f),
            style = Stroke(width = w * 0.08f),
        )
        for (row in listOf(0.36f, 0.50f, 0.64f)) {
            drawLine(tint, Offset(w * 0.37f, h * row), Offset(w * 0.63f, h * row), w * 0.07f, StrokeCap.Round)
        }
    }
}

@Composable
private fun NavIcon(label: String, icon: @Composable () -> Unit) {
    Box(Modifier.semantics { contentDescription = label }) { icon() }
}

@Composable
private fun SettingsNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val stroke = size.width * 0.08f
        drawCircle(tint, size.width * 0.30f, style = Stroke(stroke))
        drawCircle(tint, size.width * 0.10f, style = Stroke(stroke))
        repeat(8) { tooth ->
            rotate(tooth * 45f) {
                drawLine(tint, Offset(center.x, size.height * 0.08f), Offset(center.x, size.height * 0.20f), stroke, StrokeCap.Round)
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun TunerPreview() {
    TunerTheme {
        TunerApp(
            state = ScreenState(),
            onRefresh = {}, onCheckCompatibility = {}, onExportDiagnostics = {}, onDismissDiagnosticsResult = {},
            onExportCdtFailureLog = {}, onDismissCdtLogExportResult = {},
            onBackupCdt = {}, onDismissCdtBackupResult = {},
            onExportBuiltCdt = {}, onDismissCdtWriteFailurePrompt = {},
            onEnableCdt = {}, onRestoreCdt = {}, onRestoreCdtFromFile = {}, onRestoreFallbackClean = {},
            onDismissRestoreNoBackup = {}, onRebootNow = {}, onDismissReboot = {},
            onPreset = {}, onCore = {}, onThreads = {}, onDuration = {},
            onMode = {}, onWorkload = {}, onFrequency = { _, _ -> }, onStart = {}, onStop = {},
        )
    }
}

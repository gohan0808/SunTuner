package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.washy.sm8750.tuner.CdtImageExportKind
import io.washy.sm8750.tuner.R
import io.washy.sm8750.tuner.RebootPrompt
import io.washy.sm8750.tuner.ScreenState

@Composable
internal fun TunerDialogs(
    state: ScreenState,
    onDismissCdtLogExportResult: () -> Unit,
    onDismissCdtWriteFailurePrompt: () -> Unit,
    onExportBuiltCdt: () -> Unit,
    onDismissCdtBackupResult: () -> Unit,
    onRebootNow: () -> Unit,
    onDismissReboot: () -> Unit,
    onRestoreFallbackClean: () -> Unit,
    onDismissRestoreNoBackup: () -> Unit,
) {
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
}

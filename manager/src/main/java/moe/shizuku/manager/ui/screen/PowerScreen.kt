package moe.shizuku.manager.ui.screen

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.AppWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand

/** `svc power` uses the shell's REBOOT permission; `input` injects the sleep key like a keyboard. */
private enum class PowerAction(
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
    val command: String,
    @param:StringRes val confirmRes: Int? = null,
) {
    REBOOT(
        R.string.power_reboot,
        R.string.power_reboot_summary,
        "svc power reboot",
        R.string.power_reboot_confirm,
    ),
    RECOVERY(
        R.string.power_recovery,
        R.string.power_recovery_summary,
        "svc power reboot recovery",
        R.string.power_recovery_confirm,
    ),
    BOOTLOADER(
        R.string.power_bootloader,
        R.string.power_bootloader_summary,
        "svc power reboot bootloader",
        R.string.power_bootloader_confirm,
    ),
    POWER_OFF(
        R.string.power_off,
        R.string.power_off_summary,
        "svc power shutdown",
        R.string.power_off_confirm,
    ),

    /** No confirmation: sleeping the display is undone by the power button. */
    SCREEN_OFF(
        R.string.power_screen_off,
        R.string.power_screen_off_summary,
        "input keyevent 223",
    ),
}

/** Reboots ask first; nothing is read back, since a reboot ends the shell and `input` prints nothing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PowerScreen(bottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(ShizukuStateMachine.isRunning()) }
    var confirming by remember { mutableStateOf<PowerAction?>(null) }

    // The binder, not the last known state: the server may have gone without anything noticing.
    fun refresh() {
        scope.launch {
            running =
                withContext(Dispatchers.IO) {
                    ShizukuStateMachine.update() == ShizukuStateMachine.State.RUNNING
                }
        }
    }

    LaunchedEffect(Unit) { refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    fun send(action: PowerAction) {
        if (!ShizukuStateMachine.isRunning()) {
            Toast.makeText(context, R.string.power_needs_shizuku, Toast.LENGTH_SHORT).show()
            return
        }

        Log.event(AppEvent(AppWhat.POWER_ACTION))
        scope.launch {
            withContext(Dispatchers.IO) { runShellCommand(action.command) }
        }
    }

    confirming?.let { action ->
        val message = action.confirmRes ?: return@let
        AppAlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(stringResource(R.string.are_you_sure)) },
            text = { Text(stringResource(message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = null
                        send(action)
                    }
                ) {
                    Text(stringResource(R.string.continue_label))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.tab_power), onBack)

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 4.dp,
                    end = 16.dp,
                    bottom = bottomPadding,
                ),
        ) {
            item {
                Text(
                    text = stringResource(if (running) R.string.power_description else R.string.power_needs_shizuku),
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                        if (running) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }

            item {
                SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                    PowerAction.entries.forEach { action ->
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(action.titleRes)) },
                                supportingContent = {
                                    Text(stringResource(action.summaryRes))
                                },
                                enabled = running,
                                onClick = {
                                    if (action.confirmRes != null) confirming = action else send(action)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

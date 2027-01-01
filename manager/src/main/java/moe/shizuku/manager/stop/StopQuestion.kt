package moe.shizuku.manager.stop

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.manage.WifiFirewall
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.PillButton

/** What the user is told before a stop. */
private data class Consequences(
    val ends: List<String>,
    val returnsAtBoot: Boolean,
    val needsWifi: Boolean,
    val pausesHold: Boolean,
    val leavesWifiBlocks: Boolean,
)

private fun consequences(context: Context, mark: StopMark) =
    Consequences(
        ends = Background.endedBy(mark, context),
        returnsAtBoot = mark == StopMark.STOP && ShizukuSettings.startsOnBoot(),
        needsWifi = ShizukuReceiverStarter.nextStartNeedsWifi(),
        pausesHold = NetworkHold.isSet(),
        leavesWifiBlocks = WifiFirewall.outlivesStop(),
    )

/** Asks, stops, and says so when hiding stands in the way. [onDone] hears whether it was stopped. */
@Composable
internal fun StopQuestion(mark: StopMark, run: StopRun = viewModel(), onDone: (stopped: Boolean) -> Unit) {
    val context = LocalContext.current
    val told by
        produceState<Consequences?>(null, mark) {
            value = withContext(Dispatchers.IO) { consequences(context, mark) }
        }
    when (val progress = run.progress) {
        Asking ->
            told?.let { shown ->
                ConfirmDialog(
                    title = stringResource(if (mark == HARAKIRI) R.string.harakiri_title else R.string.stop_title),
                    onDismiss = { onDone(false) },
                    onConfirm = { run.begin(mark) },
                    confirmLabel = stringResource(if (mark == HARAKIRI) R.string.harakiri else R.string.stop),
                ) {
                    ConsequencesText(mark, shown)
                }
            }
        // The answer may still be that nothing was stopped.
        UnderWay -> {
            BackHandler {}
            StoppingDialog()
        }
        is Through ->
            when (val outcome = progress.outcome) {
                Stopping -> LaunchedEffect(Unit) { onDone(true) }
                Overtaken -> LaunchedEffect(Unit) { onDone(false) }
                is HidingStuck -> StuckDialog(outcome.signals) { onDone(false) }
            }
    }
}

/** Most stops are through before it shows. */
@Composable
private fun StoppingDialog() {
    val isSlow by
        produceState(false) {
            delay(QUICK_STOP_MS_MAX)
            value = true
        }
    if (!isSlow) return
    AppAlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.stop_under_way)) },
        text = { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) },
        confirmButton = {},
    )
}

private const val QUICK_STOP_MS_MAX = 300L

@Composable
private fun ConsequencesText(mark: StopMark, told: Consequences) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(if (mark == HARAKIRI) R.string.harakiri_ends else R.string.stop_ends))
        if (told.ends.isNotEmpty()) Text(told.ends.joinToString("\n") { "• $it" })
        Text(
            stringResource(
                when {
                    mark == HARAKIRI -> R.string.harakiri_returns
                    told.returnsAtBoot -> R.string.stop_returns_at_boot
                    else -> R.string.stop_returns
                }
            )
        )
        if (told.needsWifi) Text(stringResource(R.string.stop_needs_wifi))
        if (told.leavesWifiBlocks) Text(stringResource(R.string.stop_leaves_wifi_blocks))
        if (told.pausesHold) Text(stringResource(R.string.stop_pauses_hold))
    }
}

@Composable
private fun StuckDialog(signals: Set<Signal>, onDismiss: () -> Unit) {
    val names = signals.map { stringResource(it.labelRes) }.joinToString("\n") { "• $it" }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.stop_hiding_stuck_title)) },
        text = { Text(stringResource(R.string.stop_hiding_stuck, names)) },
        confirmButton = { PillButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
    )
}

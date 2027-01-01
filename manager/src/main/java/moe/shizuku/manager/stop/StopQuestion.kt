package moe.shizuku.manager.stop

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.PillButton

/** What the user is told before a stop. */
private data class Consequences(val ends: List<String>, val returnsAtBoot: Boolean, val needsWifi: Boolean)

private fun consequences(context: Context, mark: StopMark) =
    Consequences(
        ends = Background.endedBy(mark, context),
        returnsAtBoot = mark == StopMark.STOP && ShizukuSettings.startsOnBoot(),
        needsWifi = ShizukuReceiverStarter.nextStartNeedsWifi(),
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
        UnderWay -> BackHandler {}
        is Through ->
            when (val outcome = progress.outcome) {
                Stopping -> LaunchedEffect(Unit) { onDone(true) }
                Overtaken -> LaunchedEffect(Unit) { onDone(false) }
                is HidingStuck -> StuckDialog(outcome.signals) { onDone(false) }
            }
    }
}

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

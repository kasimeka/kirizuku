package moe.shizuku.manager.move

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.asFlow
import moe.shizuku.manager.R
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.settings.AppBackup
import moe.shizuku.manager.settings.ByHandList
import moe.shizuku.manager.settings.PackageNameRow
import moe.shizuku.manager.settings.message
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ErrorCard
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.UpdateProgressSection
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UpdateHelper

private val SHOWN_STEPS =
    mapOf(
        MoveStep.DOWNLOADING to R.string.move_step_download,
        MoveStep.INSTALLING to R.string.install,
        MoveStep.HANDING_OVER to R.string.move_step_hand_over,
        MoveStep.SETTING_UP to R.string.move_step_set_up,
        MoveStep.REMOVING to R.string.move_step_remove,
    )

@Composable
internal fun MoveScreen(move: Move, onEvent: (MoveEvent) -> Unit, onRemove: () -> Unit, onClose: () -> Unit) {
    Column(
        modifier =
            Modifier.fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
    ) {
        ScreenTopBar(
            BarTitle.Text(stringResource(R.string.move_title, move.app.versionName)),
            navigation = BarNavigation.Back(onClose),
        )
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (move.stage.step == OFFERED) {
                Notice(move.app, onMove = { onEvent(MoveEvent.Accepted) }, onLater = onClose)
            } else {
                Steps(move.stage)
                Now(move.stage, onTryAgain = { onEvent(MoveEvent.TriedAgain) }, onRemove = onRemove)
            }
        }
    }
}

@Composable
private fun Notice(app: NewApp, onMove: () -> Unit, onLater: () -> Unit) {
    val context = LocalContext.current
    val state by ShizukuStateMachine.asFlow().collectAsState(ShizukuStateMachine.get())
    Text(stringResource(R.string.move_intro), style = MaterialTheme.typography.bodyLarge)
    PackageNameRow(stringResource(R.string.move_old_id), context.packageName)
    PackageNameRow(stringResource(R.string.move_new_id), app.packageName)
    Heading(stringResource(R.string.move_moves_title))
    Text(stringResource(R.string.move_moves), style = MaterialTheme.typography.bodyMedium)
    Heading(stringResource(R.string.move_by_hand_title))
    ByHandList()
    if (state != ShizukuStateMachine.State.RUNNING) {
        ErrorCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.move_without_service), style = MaterialTheme.typography.bodyMedium)
            PillButtonQuiet(
                onClick = { ShizukuReceiverStarter.start(context, userInitiated = true, trigger = HOME_START) },
                enabled = state != ShizukuStateMachine.State.STARTING,
            ) {
                Text(stringResource(R.string.move_start_first))
            }
        }
    }
    Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PillButton(onClick = onMove) { Text(stringResource(R.string.move_now)) }
        PillButtonQuiet(onClick = onLater) { Text(stringResource(R.string.update_dialog_later)) }
    }
}

/** In line with the text under it, unlike the title of a card. */
@Composable
private fun Heading(text: String) {
    Text(
        text,
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun Steps(stage: MoveStage) {
    SHOWN_STEPS.forEach { (step, label) ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                step < stage.step ->
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = stringResource(R.string.done),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                stage == MoveStage.Doing(step) -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                else ->
                    Box(Modifier.padding(2.dp).size(20.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
            }
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun Now(stage: MoveStage, onTryAgain: () -> Unit, onRemove: () -> Unit) {
    when (stage) {
        is MoveStage.Failed ->
            ErrorCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stage.problem.text(), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.move_nothing_lost), style = MaterialTheme.typography.bodyMedium)
                PillButton(onClick = onTryAgain) { Text(stringResource(R.string.move_try_again)) }
            }
        MoveStage.Doing(DOWNLOADING) -> {
            val progress by UpdateHelper.installProgress.collectAsState()
            UpdateProgressSection(progress)
        }
        // With Shizuku this app is gone within seconds; otherwise the user may have dismissed Android's question.
        MoveStage.Doing(REMOVING) -> {
            Text(stringResource(R.string.move_remove_note), style = MaterialTheme.typography.bodyMedium)
            PillButton(onClick = onRemove) { Text(stringResource(R.string.move_step_remove)) }
        }
        is MoveStage.Doing -> Unit
    }
}

@Composable
private fun MoveProblem.text(): String =
    when (this) {
        MoveProblem.NotDownloaded -> stringResource(R.string.move_problem_download)
        MoveProblem.WrongApk -> stringResource(R.string.move_problem_wrong_apk)
        is MoveProblem.NotInstalled -> stringResource(R.string.move_problem_install, message.orEmpty()).trim()
        MoveProblem.NoAnswer -> stringResource(R.string.move_problem_no_answer)
        is MoveProblem.Refused -> stringResource(why.message())
        is MoveProblem.Missing -> {
            val parts = AppBackup.parts(items).map { stringResource(it) }
            stringResource(R.string.move_problem_missing, parts.joinToString())
        }
    }

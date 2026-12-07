package moe.shizuku.manager.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.module.AdbModule
import moe.shizuku.manager.module.AdbModuleManager
import moe.shizuku.manager.module.ModuleCommandRequest
import moe.shizuku.manager.module.ModuleSettings
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.ScrollToTopButton

/** An action's output stays on screen and streams while it runs; the command still goes through the review. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModuleActionScreen(module: AdbModule, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()

    var output by remember { mutableStateOf("") }
    var exitCode by remember { mutableStateOf<Int?>(null) }
    var running by remember { mutableStateOf(false) }
    var pendingCommand by remember { mutableStateOf<ModuleCommandRequest?>(null) }
    var approval by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val consoleScroll = rememberScrollState()

    val approve: suspend (ModuleCommandRequest) -> Boolean = { request ->
        if (ModuleSettings.isTrusted(module.id)) {
            true
        } else {
            val answer = CompletableDeferred<Boolean>()
            approval = answer
            pendingCommand = request
            answer.await()
        }
    }

    fun run() {
        scope.launch {
            running = true
            output = ""
            exitCode = null

            val result =
                AdbModuleManager.runAction(module, approve) { piece ->
                    output += piece
                }

            // A script that printed nothing still says it finished.
            if (output.isBlank()) output = result.combinedOutput
            exitCode = result.exitCode
            running = false
        }
    }

    // Runs on open, through the same path as the button, review included.
    LaunchedEffect(Unit) { run() }

    // Follows maxValue, which is written once the new text is measured, rather than guessing a frame ahead.
    LaunchedEffect(consoleScroll) {
        snapshotFlow { consoleScroll.maxValue }.collect { consoleScroll.scrollTo(it) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            DetailTopBar(module.name, onBack) {
                if (running) {
                    IconAction(Icons.Outlined.Stop, contentDescription = stringResource(R.string.stop)) {
                        AdbModuleManager.stopAction(module)
                    }
                } else {
                    IconAction(
                        Icons.Outlined.PlayArrow,
                        contentDescription = stringResource(R.string.modules_action_run),
                    ) {
                        run()
                    }
                }
            }

            if (running) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            exitCode?.let { code ->
                Text(
                    text = stringResource(R.string.modules_result_exit, code),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp),
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                shape = MaterialTheme.shapes.large,
            ) {
                Text(
                    text = output,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth().verticalScroll(consoleScroll).padding(14.dp),
                )
            }
        }

        ScrollToTopButton(
            scrollState = consoleScroll,
            bottomPadding = 16.dp,
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }

    pendingCommand?.let { request ->
        CommandReviewDialog(
            request = request,
            onApprove = {
                pendingCommand = null
                approval?.complete(true)
                approval = null
            },
            onReject = {
                pendingCommand = null
                approval?.complete(false)
                approval = null
            },
        )
    }
}

package moe.shizuku.manager.lockdown

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.Confirmation
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.utils.ShizukuStateMachine

internal enum class UnlockStep(@param:StringRes val text: Int, val canTry: Boolean) {
    ASK(R.string.lockdown_text, canTry = true),
    STARTING(R.string.lockdown_starting, canTry = false),
    UNLOCKING(R.string.lockdown_unlocking, canTry = false),
    NOT_STARTED(R.string.lockdown_not_started, canTry = true),
    STILL_LOCKED(R.string.lockdown_still_locked, canTry = true);

    /** The owner was confirmed, and what is wrong can be seen to in this app. */
    val canOpenApp: Boolean
        get() = this == NOT_STARTED || this == STILL_LOCKED

    /** Whoever comes back to this screen later need not be the owner. */
    fun onceOutOfSight(): UnlockStep = if (canOpenApp) ASK else this
}

/**
 * The only way out of a lockdown: the phone's owner confirms it here, and no extension hears more than that it ended.
 */
class UnlockActivity : ComponentActivity() {
    companion object {
        private val START_MAX = 60.seconds

        fun intent(context: Context): Intent =
            Intent(context, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private val step = MutableStateFlow(UnlockStep.ASK)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val now by step.collectAsState()
            ShizukuTheme { UnlockScreen(now, ::unlock, ::openApp) }
        }
        lifecycleScope.launch { Lockdowns.current.first { it == null }.also { finish() } }
        if (savedInstanceState == null) unlock()
    }

    private fun unlock() {
        if (!step.value.canTry) return
        val _ = lifecycleScope.launch {
            val answer = GrantAuthenticator.confirm(this@UnlockActivity, getString(R.string.lockdown_confirm))
            // Only the owner can have taken the screen lock away since.
            val hasNoLock = getSystemService(KeyguardManager::class.java)?.isDeviceSecure == false
            if (answer == Confirmation.CONFIRMED || hasNoLock) end()
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) step.update { it.onceOutOfSight() }
        super.onStop()
    }

    /** The screen may have been left while Shizuku was starting. */
    private fun fail(at: UnlockStep) {
        step.value = if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) at else at.onceOutOfSight()
    }

    private fun openApp() {
        if (!step.value.canOpenApp) return
        LockdownGate.letOwnerIn()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private suspend fun end() {
        if (!ShizukuStateMachine.isRunning()) {
            step.value = UnlockStep.STARTING
            val _ = ShizukuReceiverStarter.start(this, userInitiated = true, trigger = MANUAL_START)
            val isStarted = withTimeoutOrNull(START_MAX) { ShizukuStateMachine.asFlow().first { it == RUNNING } }
            if (isStarted == null) {
                fail(UnlockStep.NOT_STARTED)
                return
            }
        }
        step.value = UnlockStep.UNLOCKING
        val isOver = withContext(Dispatchers.IO) { Lockdowns.end(applicationContext) }
        if (!isOver) fail(UnlockStep.STILL_LOCKED)
    }
}

@Composable
internal fun UnlockScreen(step: UnlockStep, onUnlock: () -> Unit, onOpenApp: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.lockdown_title), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(step.text), textAlign = TextAlign.Center)
            PillButton(onClick = onUnlock, enabled = step.canTry) { Text(stringResource(R.string.lockdown_leave)) }
            if (step.canOpenApp) {
                PillButtonQuiet(onClick = onOpenApp) {
                    Text(stringResource(R.string.dialog_requesting_legacy_button_open_shizuku))
                }
            }
        }
    }
}

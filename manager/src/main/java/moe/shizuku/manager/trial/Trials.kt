package moe.shizuku.manager.trial

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.mayKeep
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine

internal enum class TrialStart {
    STARTED,
    ALREADY_ON,
    REFUSED,

    /** The owner is off, or was allowed this only for a while. */
    NOT_ALLOWED,

    /** The phone has nothing that could cut one app off from the internet. */
    NO_FIREWALL,
}

/**
 * The one trial of the phone. What was changed is on disk before it is, so that whatever ends this app or Shizuku
 * meanwhile, the next start of it puts everything back. Every call blocks.
 */
internal object Trials {
    private val recorded: MutableStateFlow<Trial?> by lazy { MutableStateFlow(read()) }

    /** The one that runs, or the last one. */
    val current: StateFlow<Trial?>
        get() = recorded.asStateFlow()

    private val network = TrialNetwork()

    fun isOn(): Boolean = recorded.value?.isOver == false

    @Synchronized
    fun start(
        context: Context,
        owner: ExtensionId,
        app: UserPackage,
        offline: Boolean,
        shell: Shell = ShizukuShell,
    ): TrialStart {
        val refusal =
            when {
                isOn() -> TrialStart.ALREADY_ON
                // Turning it off waits for this to be over, and then ends the trial.
                !mayKeep(context, owner, Capability.TRIAL) -> TrialStart.NOT_ALLOWED
                offline && !TrialNetwork.isSupported() -> TrialStart.NO_FIREWALL
                else -> null
            }
        return refusal ?: begin(context, owner, app, offline, shell)
    }

    private fun begin(
        context: Context,
        owner: ExtensionId,
        app: UserPackage,
        offline: Boolean,
        shell: Shell,
    ): TrialStart {
        val phone = TrialShell(shell)
        val before = phone.modes(app)
        val serverRun = phone.serverRun()
        val internet = if (offline) AppFirewall.uidOf(context, app)?.let(network::plan) else Internet.LeftAlone
        if (before == null || serverRun == null || internet == null) return TrialStart.REFUSED
        val last = recorded.value
        val trial =
            Trial(
                owner = owner,
                app = app,
                startedAtMs = System.currentTimeMillis(),
                serverRun = serverRun,
                internet = internet,
                endedAtMs = null,
                before = before,
                tries = emptyMap(),
                earlier = last?.history().orEmpty(),
            )
        write(trial)
        val isBlocked = phone.block(app) && network.cut(internet)
        if (!isBlocked) {
            // One that never began is no test to tell of.
            if (end(context, shell)) write(last)
            return TrialStart.REFUSED
        }
        TrialService.refresh(context)
        return TrialStart.STARTED
    }

    /** What the app tried since the last look. */
    @Synchronized
    fun look(shell: Shell = ShizukuShell) {
        val trial = recorded.value?.takeUnless { it.isOver } ?: return
        val next = trial.with(TrialShell(shell).uses(trial.app))
        if (next != trial) write(next)
    }

    /** False when something is left to put back, which the record then goes on naming. */
    @Synchronized
    fun end(context: Context, shell: Shell = ShizukuShell): Boolean {
        val trial = recorded.value?.takeUnless { it.isOver } ?: return true
        val isGone = AppFirewall.isUninstalled(trial.app)
        val isPutBack = isGone || TrialShell(shell).putBack(trial.app, trial.before)
        val internet = network.undo(trial.internet)
        val endedAtMs = System.currentTimeMillis().takeIf { isPutBack && internet.isBack }
        write(trial.copy(endedAtMs = endedAtMs, internet = internet))
        TrialService.refresh(context)
        return endedAtMs != null
    }

    /** Ends one that Shizuku or the phone stopped in, and one whose extension is off or no longer allowed it. */
    fun refresh(context: Context, shell: Shell = ShizukuShell) {
        val trial = recorded.value?.takeUnless { it.isOver }
        if (trial != null && ShizukuStateMachine.isRunning()) {
            val serverRun = TrialShell(shell).serverRun()
            val isOtherRun = serverRun != null && serverRun != trial.serverRun
            if (isOtherRun || !mayKeep(context, trial.owner, Capability.TRIAL)) {
                val _ = end(context, shell)
            }
        }
        TrialService.refresh(context)
    }

    @Synchronized
    fun unset(context: Context, id: ExtensionId) {
        if (isOn() && recorded.value?.owner == id && ShizukuStateMachine.isRunning()) {
            val _ = end(context)
        }
    }

    private fun read(): Trial? = ShizukuSettings.getPreferences().getString(Keys.KEY_TRIAL, null)?.let(::parseTrial)

    private fun write(trial: Trial?) {
        ShizukuSettings.getPreferences().edit(commit = true) {
            if (trial == null) remove(Keys.KEY_TRIAL) else putString(Keys.KEY_TRIAL, trial.stored())
        }
        recorded.value = trial
    }
}

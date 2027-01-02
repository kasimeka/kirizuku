package moe.shizuku.manager.lockdown

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.manage.PackageTools
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

internal enum class LockdownStart {
    STARTED,
    ALREADY_ON,
    NOTHING_LOCKED,
}

/**
 * The one lockdown of the phone. What is recorded lasts through a restart and a stop of Shizuku, until the phone's
 * owner confirms its end in [UnlockActivity]: extensions can start one and never end it.
 */
internal object Lockdowns {
    private const val VIBRATION_MS = 60L

    private val recorded: MutableStateFlow<Lockdown?> by lazy { MutableStateFlow(read()) }

    val current: StateFlow<Lockdown?>
        get() = recorded.asStateFlow()

    fun isOn(): Boolean = recorded.value != null

    /** Blocking. */
    @Synchronized
    fun start(
        context: Context,
        owner: ExtensionId,
        scope: LockdownScope,
        shell: Shell = ShizukuShell,
    ): LockdownStart {
        if (isOn()) return LockdownStart.ALREADY_ON
        val wanted = scope.appsToSuspend(PhoneLook.apps(context), PhoneLook.stores(context))
        // Recorded before the phone changes: a process that dies halfway leaves nothing locked that no record names.
        write(Lockdown(owner, scope, wanted))
        val suspended = wanted.filterTo(mutableSetOf()) { PackageTools.setSuspended(it, true, shell) }
        if (suspended.isEmpty()) {
            write(null)
            return LockdownStart.NOTHING_LOCKED
        }
        write(Lockdown(owner, scope, suspended))
        LockdownService.refresh(context)
        context
            .getSystemService(Vibrator::class.java)
            ?.vibrate(VibrationEffect.createOneShot(VIBRATION_MS, VibrationEffect.DEFAULT_AMPLITUDE))
        return LockdownStart.STARTED
    }

    /** False when apps are still locked, which the record then goes on naming. Blocking. */
    @Synchronized
    fun end(context: Context, shell: Shell = ShizukuShell): Boolean {
        val lockdown = recorded.value ?: return true
        val left = lockdown.suspended.filterNotTo(mutableSetOf()) { PackageTools.setSuspended(it, false, shell) }
        val stillThere = if (left.isEmpty()) left else left intersect PhoneLook.apps(context).suspended
        write(lockdown.copy(suspended = stillThere).takeIf { stillThere.isNotEmpty() })
        LockdownService.refresh(context)
        return stillThere.isEmpty()
    }

    private fun read(): Lockdown? =
        ShizukuSettings.getPreferences().getString(Keys.KEY_LOCKDOWN, null)?.let(::parseLockdown)

    private fun write(lockdown: Lockdown?) {
        ShizukuSettings.getPreferences().edit(commit = true) {
            if (lockdown == null) remove(Keys.KEY_LOCKDOWN) else putString(Keys.KEY_LOCKDOWN, lockdown.stored())
        }
        recorded.value = lockdown
    }

    fun goHome(shell: Shell = ShizukuShell): Boolean =
        shell.ok("am start -a android.intent.action.MAIN -c android.intent.category.HOME")

    /** Brings [app] to the front as its icon would. */
    fun open(app: UserPackage, shell: Shell = ShizukuShell): Boolean {
        val found =
            shell.output(
                "cmd package resolve-activity --brief ${app.user.shellArg()} " +
                    "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER ${app.packageName}"
            )
        val component = found.orEmpty().lines().lastOrNull { it.trim().startsWith("${app.packageName}/") }?.trim()
        return component != null &&
            shell.ok(
                "am start ${app.user.shellArg()} -a android.intent.action.MAIN " +
                    "-c android.intent.category.LAUNCHER -f $FLAG_NEW_TASK_RESET -n '$component'"
            )
    }

    /** NEW_TASK and RESET_TASK_IF_NEEDED, as a launcher starts an app that may be open. */
    private const val FLAG_NEW_TASK_RESET = "0x10200000"
}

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

internal sealed interface LockdownStart {
    /** [stillOpen] were to be locked, and are not. */
    data class Started(val stillOpen: Set<UserPackage>) : LockdownStart

    data object AlreadyOn : LockdownStart

    data object NothingLocked : LockdownStart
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
        if (isOn()) return LockdownStart.AlreadyOn
        val phone = PhoneLook.apps(context)
        val wanted = scope.appsToSuspend(phone, PhoneLook.stores(context))
        // Recorded before the phone changes: a process that dies halfway leaves nothing locked that no record names.
        write(Lockdown(owner, scope, wanted))
        val taken = PackageTools.setSuspended(wanted, true, shell)
        // Shizuku may have stopped before it could say so of some.
        val suspended = wanted.filterTo(mutableSetOf()) { it in taken || PhoneLook.mayBeSuspended(it) }
        if (suspended.isEmpty()) {
            write(null)
            return LockdownStart.NothingLocked
        }
        write(Lockdown(owner, scope, suspended))
        LockdownService.refresh(context)
        context
            .getSystemService(Vibrator::class.java)
            ?.vibrate(VibrationEffect.createOneShot(VIBRATION_MS, VibrationEffect.DEFAULT_AMPLITUDE))
        return LockdownStart.Started(stillOpen = wanted - suspended + scope.keptOpen(phone))
    }

    /** False when apps are still locked, which the record then goes on naming. Blocking. */
    @Synchronized
    fun end(context: Context, shell: Shell = ShizukuShell): Boolean {
        val lockdown = recorded.value ?: return true
        val left = lockdown.suspended - PackageTools.setSuspended(lockdown.suspended, false, shell)
        val stillThere = left.filterTo(mutableSetOf(), PhoneLook::mayBeSuspended)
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
}

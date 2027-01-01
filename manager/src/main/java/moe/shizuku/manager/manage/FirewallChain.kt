package moe.shizuku.manager.manage

import android.os.Build
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku

/**
 * Chain 3 on or off: whether any per-app block is in force. Shared with ShizuWall and the like; off keeps the rules.
 * Asked every time, never remembered.
 */
object FirewallChain {
    private val told = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** After each [setOn], as Android tells nobody. */
    val changes: Flow<Unit> = told

    fun isAvailable(): Boolean {
        if (!Shizuku.pingBinder()) return false
        return isOn() != null
    }

    /** Android 14 added the getters. */
    fun canReadRule(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** `chain:enabled` or `chain:disabled`; null otherwise. */
    internal fun parse(answer: String?): Boolean? =
        when {
            answer?.trim()?.endsWith(":enabled") == true -> true
            answer?.trim()?.endsWith(":disabled") == true -> false
            else -> null
        }

    fun isOn(): Boolean? {
        // The binder: a tile's fresh process has not heard from the state machine yet.
        if (!Shizuku.pingBinder()) return null

        parse(runShellCommand("cmd connectivity get-chain3-enabled"))?.let {
            return it
        }

        return FirewallApi.chainEnabled()
    }

    /** Read back: a ROM can accept the verb and do nothing; then the interface is tried. */
    fun setOn(on: Boolean): Boolean {
        if (!Shizuku.pingBinder()) return false

        runShellCommand("cmd connectivity set-chain3-enabled $on")
        val isSet =
            isOn() == on ||
                FirewallApi.setChainEnabled(on) &&
                    FirewallApi.writeApplied(wrote = true, requested = on, observed = isOn())
        val _ = told.tryEmit(Unit)
        return isSet
    }
}

package moe.shizuku.manager.trial

import android.os.Build
import moe.shizuku.manager.manage.FirewallApi
import moe.shizuku.manager.manage.FirewallApi.CHAIN_TRIAL

/** What a trial did to its app's internet, and what of that is still to be undone. */
internal sealed interface Internet {
    data object LeftAlone : Internet

    /** [uid] is the app's, which outlives the app. */
    data class Cut(val uid: Int, val undoesRule: Boolean, val undoesChain: Boolean) : Internet

    val isBack: Boolean
        get() =
            when (this) {
                LeftAlone -> true
                is Cut -> !undoesRule && !undoesChain
            }
}

/**
 * The firewall chain that trials have for themselves, so that the user's firewall stays as it is, whatever they do with
 * it meanwhile. Every write is false when it did not work, and every read null where the phone does not say.
 */
internal interface TrialFirewall {
    fun isBlocked(uid: Int): Boolean?

    fun setBlocked(uid: Int, isBlocked: Boolean): Boolean

    fun isOn(): Boolean?

    fun setOn(isOn: Boolean): Boolean
}

internal object PhoneFirewall : TrialFirewall {
    override fun isBlocked(uid: Int): Boolean? = FirewallApi.isBlocked(FirewallApi.blockedRule(uid, CHAIN_TRIAL))

    override fun setBlocked(uid: Int, isBlocked: Boolean): Boolean =
        FirewallApi.setBlocked(uid, isBlocked, CHAIN_TRIAL) &&
            FirewallApi.writeApplied(wrote = true, requested = isBlocked, observed = isBlocked(uid))

    override fun isOn(): Boolean? = FirewallApi.chainEnabled(CHAIN_TRIAL)

    override fun setOn(isOn: Boolean): Boolean =
        FirewallApi.setChainEnabled(isOn, CHAIN_TRIAL) &&
            FirewallApi.writeApplied(wrote = true, requested = isOn, observed = isOn())
}

internal class TrialNetwork(private val firewall: TrialFirewall = PhoneFirewall) {
    companion object {
        fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }

    /** Android 13 does not say what is set, which then is nothing. */
    fun plan(uid: Int): Internet.Cut =
        Internet.Cut(uid, undoesRule = firewall.isBlocked(uid) != true, undoesChain = firewall.isOn() != true)

    fun cut(plan: Internet): Boolean =
        when (plan) {
            Internet.LeftAlone -> true
            is Internet.Cut -> firewall.setBlocked(plan.uid, true) && firewall.setOn(true)
        }

    /** With what is still to be undone. */
    fun undo(done: Internet): Internet =
        when (done) {
            Internet.LeftAlone -> done
            is Internet.Cut ->
                done.copy(
                    undoesRule = done.undoesRule && !unblock(done.uid),
                    undoesChain = done.undoesChain && !firewall.setOn(false),
                )
        }

    /** Android fails to take away a rule that is not there, as after a restart, so one is made for it to take. */
    private fun unblock(uid: Int): Boolean =
        firewall.isBlocked(uid) == false ||
            firewall.setBlocked(uid, false) ||
            (firewall.setBlocked(uid, true) && firewall.setBlocked(uid, false))
}

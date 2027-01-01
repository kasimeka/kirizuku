package moe.shizuku.manager.manage

import android.content.Context
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.FirewallEvent
import moe.shizuku.manager.log.Log

/**
 * Putting back whatever the platform has lost.
 *
 * A firewall block is `cmd connectivity` state, which belongs to the framework: a full reboot takes it, and so does a
 * soft one, where only the framework restarts and the kernel keeps running. The list of what was blocked is this app's
 * and survives either, so afterwards every blocked app is online again with only the list still saying otherwise -
 * issue #75 from the reporting side.
 *
 * Run when a server comes up rather than at boot, because the commands need the shell and there is none until Shizuku
 * is running. Nothing decides in advance whether this is needed: the platform is asked what it still has, so a reboot,
 * a soft reboot and a state somebody else changed mid-session are all one case. Uptime is no guide: a soft reboot does
 * not reset it, and the state is gone all the same.
 *
 * Only the lists that are this app's are here. Autostart is an app op, which the platform keeps across a reboot and
 * reports back, so there is nothing to put back; and the hiding lists are applied while a listed app is in front by
 * design, not kept on for the device.
 */
object LabsReapply {
    /** Android may still be starting, and then refuses. */
    private const val TRIES = 3
    private const val TRY_AGAIN_MS = 5_000L

    /** Far beyond what the commands of a list of every app take. */
    private const val PUT_BACK_MS_MAX = 600_000L

    private enum class Rules {
        /** Since a server came up, until they were all tried. */
        PENDING,
        RESTORED,
        INCOMPLETE,
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rules = MutableStateFlow(Rules.PENDING)
    private val job = AtomicReference<Job?>()

    /** Whether every firewall rule is in force again since the server came up. */
    fun areRulesRestored(): Boolean = rules.value == RESTORED

    /** A server came up, and [putBack] is about to be called for it. */
    fun expect() {
        rules.value = PENDING
    }

    /** Returns once [putBack] is through. */
    suspend fun awaitPutBack() {
        val _ = withTimeoutOrNull(PUT_BACK_MS_MAX) { rules.first { it != PENDING } }
    }

    /**
     * Forgets the records of users confirmed gone, which needs the shell too, then looks at the firewall list and puts
     * back what is missing, logging what it found.
     *
     * Silent when there is nothing blocked, and a line either way when there is - an automation author reading the log
     * should be able to tell "nothing was lost" from "nothing ran".
     */
    fun putBack() {
        val context = ShizukuApplication.appContext
        expect()

        WifiFirewall.watch(context)
        val before = job.getAndSet(null)
        job.set(
            scope.launch {
                // One of an earlier server would answer for this one.
                before?.cancelAndJoin()
                val _ = runCatching { UserRecords.forgetDeletedUsers() }
                ensureActive()
                var isDone = putBackBlocks(context)
                repeat(TRIES - 1) {
                    if (isDone) return@repeat
                    delay(TRY_AGAIN_MS)
                    isDone = putBackBlocks(context)
                }
                ensureActive()
                rules.value = if (isDone) RESTORED else INCOMPLETE
            }
        )
    }

    private fun putBackBlocks(context: Context): Boolean {
        val isWifiInForce =
            runCatching { WifiFirewall.reapply(context) }
                .onFailure { Log.event(FirewallEvent(REAPPLY_FAILED, error = ErrorClass.of(it))) }
                .getOrDefault(false)
        return putBackPlatformBlocks(context) && isWifiInForce
    }

    private fun putBackPlatformBlocks(context: Context): Boolean {
        if (FirewallList.readFirewallBlocked().isEmpty()) return true
        return runCatching { AppFirewall.reapplyNetworkBlocked(context) }
            .onSuccess { Log.event(FirewallEvent(REAPPLIED, count = it.count)) }
            .onFailure { Log.event(FirewallEvent(REAPPLY_FAILED, error = ErrorClass.of(it))) }
            .getOrNull()
            ?.isWhole == true
    }
}

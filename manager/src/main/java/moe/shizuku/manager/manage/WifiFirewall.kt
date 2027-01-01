package moe.shizuku.manager.manage

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys
import moe.shizuku.manager.log.FirewallEvent
import moe.shizuku.manager.log.FirewallWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.manage.gate.FIREWALL_GATE
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.withoutUsers
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.guardedScope
import rikka.shizuku.server.readKernelBootId

/**
 * Blocks apps on Wi-Fi with rules of the kernel's own, as Android's firewall cannot tell Wi-Fi apart. Only root may
 * write them, and a restart of the phone takes them away.
 *
 * All of them sit in a chain of this app's, which is replaced as a whole: what Android or another app keeps in theirs
 * is never touched. An app behind a VPN is not seen here, as its traffic leaves under the VPN app's name.
 */
object WifiFirewall {
    private const val MAIN_CHAIN = "KIRI_FW"
    private const val WAIT_S = 5
    private val FAMILIES = listOf("iptables", "ip6tables")

    private val scope = guardedScope()
    private val isWatched = AtomicBoolean()

    /** One for each Android user, as this app in each keeps a list of its own. */
    private val chain: String by lazy {
        val user = UserHandleCompat.myUserId()
        if (user == 0) MAIN_CHAIN else "${MAIN_CHAIN}_$user"
    }

    fun isSupported(): Boolean = liveServerKind() == ROOT

    /** False when the kernel did not take it: the list then stays as it was. Blocking. */
    @Synchronized
    fun setBlocked(context: Context, app: UserPackage, blocked: Boolean, shell: Shell = ShizukuShell): Boolean {
        if (blocked && AppFirewall.uidOf(context, app) == null) return false
        val before = FirewallList.readWifiBlocked()
        val after = if (blocked) before + app else before - app
        if (blocked) endLift()
        val isInForce = BlockedGates.isEnabled(FIREWALL_GATE) && !isLifted()
        val isTaken = !isInForce || replace(before = before, after = after, context, shell)
        if (isTaken) {
            FirewallList.rememberWifiBlocked(after)
            if (blocked) letChainsCount()
        } else {
            Log.event(FirewallEvent(WIFI_RULES_REFUSED, PackageName(app.packageName), blocked = blocked))
        }
        return isTaken
    }

    /**
     * All of [after] or, as far as the kernel lets it, [before]: one of the two tables may take what the other refuses.
     */
    private fun replace(before: Set<UserPackage>, after: Set<UserPackage>, context: Context, shell: Shell): Boolean {
        val uids = uidsOf(context, after)
        if (!uids.areAll) return false
        val isDone = write(uids.known, shell)
        if (!isDone) {
            val _ = write(uidsOf(context, before).known, shell)
        }
        return isDone
    }

    /** Puts the kernel in step with the list and the firewall's switch; true when it is. Blocking. */
    @Synchronized
    fun reapply(context: Context, shell: Shell = ShizukuShell): Boolean {
        val listed = FirewallList.readWifiBlocked()
        // Without root there are no rules to put back: a dropped server cannot, and a restart took them.
        if (!isSupported()) return listed.isEmpty() || !BlockedGates.isEnabled(FIREWALL_GATE)
        if (isLifted()) return true
        if (listed.isEmpty() && !hasRules(shell)) return true
        val uids = uidsOf(context, if (BlockedGates.isEnabled(FIREWALL_GATE)) listed else emptySet())
        val isDone = write(uids.known, shell) && uids.areAll
        if (uids.known.isNotEmpty()) letChainsCount()
        Log.event(
            if (isDone) FirewallEvent(WIFI_RULES_REAPPLIED, count = listed.size)
            else FirewallEvent(FirewallWhat.WIFI_RULES_REFUSED)
        )
        return isDone
    }

    /**
     * Lets every app through, or blocks those listed again. It keeps the list, and lasts until the phone restarts, as
     * the switch of Android's own chain does.
     */
    @Synchronized
    fun setLifted(context: Context, lifted: Boolean, shell: Shell = ShizukuShell): Boolean {
        if (lifted) ShizukuSettings.getPreferences().edit { putString(Keys.KEY_WIFI_FIREWALL_LIFTED, bootId()) }
        else endLift()
        return when {
            !isSupported() -> true
            lifted -> !hasRules(shell) || write(emptySet(), shell)
            else -> reapply(context, shell)
        }
    }

    private fun endLift() = ShizukuSettings.getPreferences().edit { remove(Keys.KEY_WIFI_FIREWALL_LIFTED) }

    /** A block that switches Android's chain on again has these count again too. Blocking. */
    fun followChain(context: Context) {
        if (isLifted()) {
            val _ = setLifted(context, false)
        }
    }

    private fun isLifted(): Boolean =
        ShizukuSettings.getPreferences().getString(Keys.KEY_WIFI_FIREWALL_LIFTED, null) == bootId()

    private fun bootId(): String = readKernelBootId()?.value.orEmpty()

    /** The switch that people see is that of Android's own chain, which is off after a restart. */
    private fun letChainsCount() {
        if (FirewallChain.isOn() == false) {
            val _ = FirewallChain.setOn(true)
        }
    }

    /** Whether a stop leaves apps blocked: the kernel keeps the rules until the phone restarts. */
    fun outlivesStop(): Boolean =
        isSupported() &&
            BlockedGates.isEnabled(FIREWALL_GATE) &&
            !isLifted() &&
            FirewallList.readWifiBlocked().isNotEmpty()

    /**
     * Looks again each time Wi-Fi connects: what else writes rules then may have taken the way into the chain, and an
     * app that was installed again has another uid.
     */
    fun watch(context: Context) {
        if (!isWatched.compareAndSet(false, true)) return
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val onConnected =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val _ = scope.launch { keepInForce(context) }
                }
            }
        context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(wifi, onConnected)
    }

    @Synchronized
    internal fun keepInForce(context: Context, shell: Shell = ShizukuShell) {
        if (!outlivesStop()) return
        val uids = uidsOf(context, FirewallList.readWifiBlocked()).known
        val isInForce = FAMILIES.all { shell.ok("$it -w $WAIT_S -C OUTPUT -j $chain") && written(it, shell) == uids }
        if (!isInForce) {
            val _ = reapply(context, shell)
        }
    }

    private fun hasRules(shell: Shell): Boolean = FAMILIES.any { !written(it, shell).isNullOrEmpty() }

    private fun written(tool: String, shell: Shell): Set<Int>? =
        uidsIn(shell.output("$tool -w $WAIT_S -S $chain 2>/dev/null"))

    /** The rules go at the next [reapply]. */
    @Synchronized
    fun forgetUsers(gone: Set<UserId>) =
        FirewallList.rememberWifiBlocked(FirewallList.readWifiBlocked().withoutUsers(gone))

    private class Uids(val known: Set<Int>, val areAll: Boolean)

    /** An app that is not there has no uid to block, and is looked for again the next time. */
    private fun uidsOf(context: Context, apps: Set<UserPackage>): Uids {
        val found = apps.associateWith { AppFirewall.uidOf(context, it) }
        return Uids(
            known = found.values.filterNotNullTo(sortedSetOf()),
            areAll = found.all { (app, uid) -> uid != null || AppFirewall.isUninstalled(app) },
        )
    }

    private fun write(uids: Set<Int>, shell: Shell): Boolean = FAMILIES.all {
        shell.ok(script(it, uids)) && written(it, shell) == uids
    }

    /** Naming the chain empties it, and all of it is taken or nothing. */
    internal fun script(tool: String, uids: Set<Int>, chain: String = this.chain): String {
        val lines =
            listOf("*filter", ":$chain - [0:0]") +
                uids.map { "-A $chain -o wlan+ -m owner --uid-owner $it -j REJECT" } +
                "COMMIT"
        return "printf '%s\\n' ${lines.joinToString(" ") { "'$it'" }} | $tool-restore -w $WAIT_S --noflush && " +
            "{ $tool -w $WAIT_S -C OUTPUT -j $chain 2>/dev/null || $tool -w $WAIT_S -I OUTPUT -j $chain; }"
    }

    /** The uids in what `-S` prints of the chain; null when it printed nothing of it. */
    internal fun uidsIn(listing: String?, chain: String = this.chain): Set<Int>? =
        listing
            ?.takeIf { "-N $chain" in it }
            ?.let { text -> RULE.findAll(text).mapTo(sortedSetOf()) { it.groupValues[1].toInt() } }

    private val RULE = Regex("-A \\S+ .*--uid-owner (\\d+) ")
}

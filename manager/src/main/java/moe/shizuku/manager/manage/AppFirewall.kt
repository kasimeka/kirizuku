package moe.shizuku.manager.manage

import android.content.Context
import android.os.Build
import moe.shizuku.manager.log.FirewallEvent
import moe.shizuku.manager.log.FirewallWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.manage.gate.FIREWALL_GATE
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.userPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuSystemApis

object AppFirewall {

    fun supportsMobileOnly(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Cleared on the old chain first (a uid can be in both); restored if the new one will not take. */
    fun setFirewallMobileOnly(
        context: Context,
        app: UserPackage,
        mobileOnly: Boolean,
        shell: Shell = ShizukuShell,
    ): Boolean {
        if (!supportsMobileOnly()) return false

        if ((app in FirewallList.readFirewallMobileOnly()) == mobileOnly) return true

        val blocked = app in FirewallList.readFirewallBlocked() || readNetworkBlocked(context, app, shell) == true
        val moved = !blocked || moveChain(context, app, mobileOnly)
        if (moved) FirewallList.rememberMobileOnly(app, mobileOnly)
        return moved
    }

    private fun moveChain(context: Context, app: UserPackage, mobileOnly: Boolean): Boolean {
        val uid = uidOf(context, app) ?: return false
        val oldChain = if (mobileOnly) FirewallApi.CHAIN else FirewallApi.CHAIN_METERED
        val newChain = if (mobileOnly) FirewallApi.CHAIN_METERED else FirewallApi.CHAIN

        return when {
            !FirewallApi.setBlocked(uid, false, oldChain) -> false
            FirewallApi.setBlocked(uid, true, newChain) -> true
            else -> {
                FirewallApi.setBlocked(uid, true, oldChain)
                false
            }
        }
    }

    /** Asked, not remembered: other apps (ShizuWall) set it too. */
    private fun readNetworkBlocked(context: Context, app: UserPackage, shell: Shell): Boolean? {

        val chain = firewallChain(app)

        // The command knows only this user's packages and not the metered chain.
        val fromCommand =
            if (chain == FirewallApi.CHAIN && app.isOwn()) commandBlocked(app.packageName, shell) else null

        // Some ROMs lack the command.
        return fromCommand ?: uidOf(context, app)?.let { FirewallApi.isBlocked(FirewallApi.blockedRule(it, chain)) }
    }

    private fun commandBlocked(packageName: String, shell: Shell): Boolean? {
        val answer = shell.output("cmd connectivity get-package-networking-enabled $packageName")
        return when {
            answer?.endsWith(":deny") == true -> true
            answer?.endsWith(":allow") == true -> false
            else -> null
        }
    }

    /** Android 13 cannot read a rule back, so this app's record stands in. */
    internal fun readNetworkBlockedForDisplay(
        context: Context,
        app: UserPackage,
        shell: Shell = ShizukuShell,
    ): Boolean? = readNetworkBlocked(context, app, shell) ?: (app in FirewallList.readFirewallBlocked())

    private data class UidLookup(val uid: Int?, val confirmedAbsent: Boolean)

    private fun lookupUid(context: Context, app: UserPackage): UidLookup {
        val shellResult = ShizukuSystemApis.queryPackageInfoAsShell(app.packageName, 0L, app.user.value)
        return if (shellResult.isSuccess) {
            val info = shellResult.getOrNull()
            UidLookup(uid = info?.applicationInfo?.uid, confirmedAbsent = info == null)
        } else {
            UidLookup(uid = InstalledPackages.local(context, app, 0)?.applicationInfo?.uid, confirmedAbsent = false)
        }
    }

    /** False while that cannot be told. */
    fun isUninstalled(app: UserPackage): Boolean {
        val found = ShizukuSystemApis.queryPackageInfoAsShell(app.packageName, 0L, app.user.value)
        return found.isSuccess && found.getOrNull() == null
    }

    /** Through the shell, so hidden and other-user packages resolve. */
    internal fun uidOf(context: Context, app: UserPackage): Int? = lookupUid(context, app).uid

    /** Only when the lookup confirmed the package is gone; a failed lookup keeps the record. */
    internal fun unblockMissingUidApplied(blocked: Boolean, confirmedAbsent: Boolean): Boolean =
        !blocked && confirmedAbsent

    private fun firewallChain(app: UserPackage): Int =
        if (supportsMobileOnly() && app in FirewallList.readFirewallMobileOnly()) {
            FirewallApi.CHAIN_METERED
        } else {
            FirewallApi.CHAIN
        }

    /** Every block there is, on Wi-Fi alone too, in force or let go. False when not every app took it. Blocking. */
    fun setEnabled(context: Context, on: Boolean): Boolean {
        val isDone =
            BlockedGates.set(FIREWALL_GATE, on, FirewallList::readFirewallBlockedInstalled) { app, block ->
                setNetworkBlocked(context, app, block)
            }
        return (!WifiFirewall.isSupported() || WifiFirewall.reapply(context)) && isDone
    }

    /** The switch for all rules at once, which keeps them. False when Android left it as it was. Blocking. */
    fun setInForce(context: Context, on: Boolean): Boolean {
        val isSet = FirewallChain.setOn(on)
        return WifiFirewall.setLifted(context, !on) && isSet
    }

    /** The chain is switched on first and left on: turning it off would unblock what others blocked through it. */
    fun setNetworkBlocked(
        context: Context,
        app: UserPackage,
        blocked: Boolean,
        shell: Shell = ShizukuShell,
    ): Boolean {

        val chainOn = FirewallChain.isOn() == true || FirewallChain.setOn(true)
        // A rule on a chain that is off blocks nothing, so a block is not reported as made.
        if (blocked && !chainOn) return false
        if (chainOn) WifiFirewall.followChain(context)

        val chain = firewallChain(app)
        val lookup = lookupUid(context, app)
        val uid = lookup.uid
        return when {
            uid == null -> dropMissing(app, blocked, lookup.confirmedAbsent)
            chain == FirewallApi.CHAIN && app.isOwn() && blockByCommand(context, app, blocked, shell) -> true
            else -> blockByInterface(app, uid, chain, blocked)
        }
    }

    private fun dropMissing(app: UserPackage, blocked: Boolean, confirmedAbsent: Boolean): Boolean {
        val dropped = unblockMissingUidApplied(blocked, confirmedAbsent)
        val name = PackageName(app.packageName)
        if (dropped) {
            Log.event(FirewallEvent(STALE_BLOCK_DROPPED, name))
            FirewallList.rememberFirewallBlocked(app, false)
        } else {
            Log.event(FirewallEvent(NO_UID, name))
        }
        return dropped
    }

    /** Read back: a ROM can accept the verb and change nothing. */
    private fun blockByCommand(context: Context, app: UserPackage, blocked: Boolean, shell: Shell): Boolean {
        val value = if (blocked) "false" else "true"
        val commandWrote = shell.ok("cmd connectivity set-package-networking-enabled $value ${app.packageName}")
        val commandRead = readNetworkBlocked(context, app, shell)
        val applied = FirewallApi.writeApplied(commandWrote, blocked, commandRead)
        Log.event(
            FirewallEvent(
                FirewallWhat.SET_BY_COMMAND,
                PackageName(app.packageName),
                blocked = blocked,
                written = commandWrote,
                readBack = commandRead,
            )
        )
        if (applied) FirewallList.rememberFirewallBlocked(app, blocked)
        return applied
    }

    private fun blockByInterface(app: UserPackage, uid: Int, chain: Int, blocked: Boolean): Boolean {
        val wrote = FirewallApi.setBlocked(uid, blocked, chain)
        val observed = if (wrote) FirewallApi.isBlocked(FirewallApi.blockedRule(uid, chain)) else null
        val applied = FirewallApi.writeApplied(wrote = wrote, requested = blocked, observed = observed)
        val what = if (wrote) FirewallWhat.SET_BY_INTERFACE else FirewallWhat.INTERFACE_REFUSED
        Log.event(FirewallEvent(what, PackageName(app.packageName), blocked = blocked, readBack = observed))

        if (applied) FirewallList.rememberFirewallBlocked(app, blocked)
        return applied
    }

    /** Recorded, still installed, and not blocked now. */
    internal fun toReapply(
        recorded: Set<UserPackage>,
        installed: Set<UserPackage>,
        blockedNow: (UserPackage) -> Boolean,
    ): Set<UserPackage> = (recorded intersect installed).filterNot(blockedNow).toSet()

    /** Framework state, lost on a soft reboot too, so the platform is asked what is still blocked. */
    fun reapplyNetworkBlocked(context: Context, shell: Shell = ShizukuShell): Reapplied {
        val recorded = FirewallList.readFirewallBlocked()
        if (recorded.isEmpty()) return Reapplied(count = 0, isWhole = true)

        // Android 13 cannot read, so everything is put back; elsewhere a failed read counts as blocked.
        val canRead = FirewallChain.canReadRule()
        val installed = installedApps(context)
        var isKnown = (recorded - installed).all(::isUninstalled)
        val gone =
            toReapply(recorded, installed) { app ->
                val isBlocked = if (canRead) readNetworkBlocked(context, app, shell) else false
                if (isBlocked == null) isKnown = false
                isBlocked != false
            }
        val count = gone.count { setNetworkBlocked(context, it, true, shell) }
        return Reapplied(count, isWhole = isKnown && count == gone.size)
    }

    /** [count] blocks were put back; [isWhole] when every block there is to be is known to be in force. */
    data class Reapplied(val count: Int, val isWhole: Boolean)

    /** Including work profiles and clones. */
    private fun installedApps(context: Context): Set<UserPackage> =
        UserApps.installed(context, 0).mapNotNullTo(mutableSetOf()) { it.userPackage() }
}

package moe.shizuku.manager.manage

import android.content.Context
import android.os.Build
import moe.shizuku.manager.log.FirewallEvent
import moe.shizuku.manager.log.FirewallWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.utils.ShizukuSystemApis
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.runShellCommand

object AppFirewall {

    fun supportsMobileOnly(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Cleared on the old chain first (a uid can be in both); restored if the new one will not take. */
    fun setFirewallMobileOnly(context: Context, key: String, mobileOnly: Boolean): Boolean {
        if (!supportsMobileOnly()) return false

        if ((key in FirewallList.readFirewallMobileOnly()) == mobileOnly) return true

        val blocked = key in FirewallList.readFirewallBlocked() || readNetworkBlocked(context, key) == true
        val moved = !blocked || moveChain(context, key, mobileOnly)
        if (moved) FirewallList.rememberMobileOnly(key, mobileOnly)
        return moved
    }

    private fun moveChain(context: Context, key: String, mobileOnly: Boolean): Boolean {
        val uid = uidOf(context, FirewallKey.packageOf(key), FirewallKey.userIdOf(key)) ?: return false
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
    private fun readNetworkBlocked(context: Context, key: String): Boolean? {

        val packageName = FirewallKey.packageOf(key)
        val userId = FirewallKey.userIdOf(key)
        val chain = firewallChain(key)

        // The command knows only this user's packages and not the metered chain.
        val fromCommand =
            if (chain == FirewallApi.CHAIN && userId == UserHandleCompat.myUserId()) commandBlocked(packageName)
            else null

        // Some ROMs lack the command.
        return fromCommand
            ?: uidOf(context, packageName, userId)?.let { FirewallApi.isBlocked(FirewallApi.blockedRule(it, chain)) }
    }

    private fun commandBlocked(packageName: String): Boolean? {
        val answer = runShellCommand("cmd connectivity get-package-networking-enabled $packageName")
        return when {
            answer?.endsWith(":deny") == true -> true
            answer?.endsWith(":allow") == true -> false
            else -> null
        }
    }

    /** Android 13 cannot read a rule back, so this app's record stands in. */
    internal fun readNetworkBlockedForDisplay(context: Context, key: String): Boolean? =
        readNetworkBlocked(context, key) ?: (key in FirewallList.readFirewallBlocked())

    private data class UidLookup(val uid: Int?, val confirmedAbsent: Boolean)

    private fun lookupUid(context: Context, packageName: String, userId: Int): UidLookup {
        val shellResult = ShizukuSystemApis.queryPackageInfoAsShell(packageName, 0L, userId)
        return if (shellResult.isSuccess) {
            val info = shellResult.getOrNull()
            UidLookup(uid = info?.applicationInfo?.uid, confirmedAbsent = info == null)
        } else {
            UidLookup(uid = localUid(context, packageName, userId), confirmedAbsent = false)
        }
    }

    private fun localUid(context: Context, packageName: String, userId: Int): Int? =
        if (userId == UserHandleCompat.myUserId()) {
            runCatching { context.packageManager.getPackageInfo(packageName, 0)?.applicationInfo?.uid }.getOrNull()
        } else {
            null
        }

    /** Through the shell, so hidden and other-user packages resolve. */
    private fun uidOf(context: Context, packageName: String, userId: Int): Int? =
        lookupUid(context, packageName, userId).uid

    /** Only when the lookup confirmed the package is gone; a failed lookup keeps the record. */
    internal fun unblockMissingUidApplied(blocked: Boolean, confirmedAbsent: Boolean): Boolean =
        !blocked && confirmedAbsent

    private fun firewallChain(key: String): Int =
        if (supportsMobileOnly() && key in FirewallList.readFirewallMobileOnly()) {
            FirewallApi.CHAIN_METERED
        } else {
            FirewallApi.CHAIN
        }

    /** The chain is switched on first and left on: turning it off would unblock what others blocked through it. */
    fun setNetworkBlocked(context: Context, key: String, blocked: Boolean): Boolean {

        if (FirewallChain.isOn() != true) {
            FirewallChain.setOn(true)
        }

        val userId = FirewallKey.userIdOf(key)
        val chain = firewallChain(key)
        val lookup = lookupUid(context, FirewallKey.packageOf(key), userId)
        val uid = lookup.uid
        return when {
            uid == null -> dropMissing(key, blocked, lookup.confirmedAbsent)
            chain == FirewallApi.CHAIN &&
                userId == UserHandleCompat.myUserId() &&
                blockByCommand(context, key, blocked) -> true
            else -> blockByInterface(key, uid, chain, blocked)
        }
    }

    private fun dropMissing(key: String, blocked: Boolean, confirmedAbsent: Boolean): Boolean {
        val dropped = unblockMissingUidApplied(blocked, confirmedAbsent)
        val app = PackageName(FirewallKey.packageOf(key))
        if (dropped) {
            Log.event(FirewallEvent(FirewallWhat.STALE_BLOCK_DROPPED, app))
            FirewallList.rememberFirewallBlocked(key, false)
        } else {
            Log.event(FirewallEvent(FirewallWhat.NO_UID, app))
        }
        return dropped
    }

    /** Read back: a ROM can accept the verb and change nothing. */
    private fun blockByCommand(context: Context, key: String, blocked: Boolean): Boolean {
        val value = if (blocked) "false" else "true"
        val commandWrote =
            shellOk("cmd connectivity set-package-networking-enabled $value ${FirewallKey.packageOf(key)}")
        val commandRead = readNetworkBlocked(context, key)
        val applied = FirewallApi.writeApplied(commandWrote, blocked, commandRead)
        Log.event(
            FirewallEvent(
                FirewallWhat.SET_BY_COMMAND,
                PackageName(FirewallKey.packageOf(key)),
                blocked = blocked,
                written = commandWrote,
                readBack = commandRead,
            )
        )
        if (applied) FirewallList.rememberFirewallBlocked(key, blocked)
        return applied
    }

    private fun blockByInterface(key: String, uid: Int, chain: Int, blocked: Boolean): Boolean {
        val wrote = FirewallApi.setBlocked(uid, blocked, chain)
        val observed = if (wrote) FirewallApi.isBlocked(FirewallApi.blockedRule(uid, chain)) else null
        val applied = FirewallApi.writeApplied(wrote = wrote, requested = blocked, observed = observed)
        val what = if (wrote) FirewallWhat.SET_BY_INTERFACE else FirewallWhat.INTERFACE_REFUSED
        Log.event(FirewallEvent(what, PackageName(FirewallKey.packageOf(key)), blocked = blocked, readBack = observed))

        if (applied) FirewallList.rememberFirewallBlocked(key, blocked)
        return applied
    }

    /** Recorded, still installed, and not blocked now. */
    internal fun toReapply(
        recorded: Set<String>,
        installed: Set<String>,
        blockedNow: (String) -> Boolean,
    ): Set<String> = (recorded intersect installed).filterNot(blockedNow).toSet()

    /**
     * Framework state, lost on a soft reboot too, so the platform is asked what is still blocked. Returns how many
     * took.
     */
    fun reapplyNetworkBlocked(context: Context): Int {
        val recorded = FirewallList.readFirewallBlocked()
        if (recorded.isEmpty()) return 0

        // Android 13 cannot read, so everything is put back; elsewhere a failed read counts as blocked.
        val canRead = FirewallChain.canReadRule()
        val gone =
            toReapply(recorded, installedFirewallKeys(context)) { key ->
                !canRead || readNetworkBlocked(context, key) != false
            }
        return gone.count { setNetworkBlocked(context, it, true) }
    }

    /** Including work profiles and clones. */
    private fun installedFirewallKeys(context: Context): Set<String> =
        InstalledPackages.allUsers(context, 0)
            .mapNotNull { pi ->
                pi.applicationInfo?.uid?.let { FirewallKey.fromUid(it, pi.packageName) }
            }
            .toSet()
}

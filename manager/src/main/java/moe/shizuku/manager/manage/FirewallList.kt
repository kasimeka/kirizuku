package moe.shizuku.manager.manage

import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.deletedUsers
import moe.shizuku.manager.users.getUserPackages
import moe.shizuku.manager.users.putUserPackages
import moe.shizuku.manager.users.userPackage
import moe.shizuku.manager.users.users
import moe.shizuku.manager.utils.ShizukuSystemApis

/**
 * This app's own record of the firewall list: what it blocked, and which of those lose only mobile data.
 *
 * The platform can answer for one package at a time and not for the list, so the list is kept here; [AppFirewall] is
 * what asks the platform and writes the rules.
 */
object FirewallList {

    /** Where the firewall list's own record of what it blocked is kept. */
    private const val PREF_FIREWALL_BLOCKED = "firewall_blocked_packages"

    /** Where the apps that lose only mobile data are kept. */
    private const val PREF_FIREWALL_MOBILE_ONLY = "firewall_mobile_only_packages"

    /** Where the apps are kept that the kernel's rules block on Wi-Fi; see [WifiFirewall]. */
    private const val PREF_FIREWALL_WIFI = "firewall_wifi_packages"

    fun readWifiBlocked(): Set<UserPackage> = ShizukuSettings.getPreferences().getUserPackages(PREF_FIREWALL_WIFI)

    internal fun rememberWifiBlocked(apps: Set<UserPackage>) {
        ShizukuSettings.getPreferences().edit { putUserPackages(PREF_FIREWALL_WIFI, apps) }
    }

    /** Apps this list should block only on metered networks. */
    fun readFirewallMobileOnly(): Set<UserPackage> =
        ShizukuSettings.getPreferences().getUserPackages(PREF_FIREWALL_MOBILE_ONLY)

    /**
     * The packages this app has blocked with the platform's firewall, as far as it knows.
     *
     * The platform can answer for one package at a time and there is no way to ask it for the list - the command needs
     * a package name, and six hundred shell round trips is not a screen anybody would wait for - so the set is
     * remembered here, written whenever this app blocks or unblocks something. The app's own page asks the platform
     * directly, because one answer is cheap, and that page is where the truth is read: another app can block a package
     * through the same chain, and this list will not know it.
     */
    fun readFirewallBlocked(): Set<UserPackage> =
        ShizukuSettings.getPreferences().getUserPackages(PREF_FIREWALL_BLOCKED)

    /**
     * Filters recorded firewall entries down to packages still on the device.
     *
     * Only prunes entries belonging to users whose shell package listing completed with results; entries for users
     * whose listing failed or was skipped are preserved so a partial enumeration never drops a work-profile block. An
     * entry is also dropped when the shell confirms its user no longer exists, which is what a removed work profile
     * leaves behind.
     */
    internal fun installedFirewallBlocked(
        recorded: Set<UserPackage>,
        installed: Set<UserPackage>,
        enumeratedUsers: Set<UserId>,
        deletedUsers: Set<UserId> = emptySet(),
    ): Set<UserPackage> {
        if (enumeratedUsers.isEmpty() && deletedUsers.isEmpty()) return recorded
        return recorded.filterTo(mutableSetOf()) { app ->
            app.user !in deletedUsers && (app.user !in enumeratedUsers || app in installed)
        }
    }

    /**
     * Applies a prune snapshot to the latest recorded set without dropping entries added while package enumeration was
     * in flight.
     */
    internal fun applyFirewallPrune(
        current: Set<UserPackage>,
        recordedBefore: Set<UserPackage>,
        activeAfter: Set<UserPackage>,
    ): Set<UserPackage> = current - (recordedBefore - activeAfter)

    private data class FirewallEnumeration(
        val installed: Set<UserPackage>,
        val enumeratedUsers: Set<UserId>,
        val deletedUsers: Set<UserId>,
    )

    private val firewallBlockedLock = Any()

    private fun enumerateInstalled(recorded: Set<UserPackage>): FirewallEnumeration {
        val users = Users.allOrNull() ?: return FirewallEnumeration(emptySet(), emptySet(), emptySet())
        val listed = users.mapNotNull { user ->
            ShizukuSystemApis.getInstalledPackagesAsShellOrNull(0L, user.id.value)
                ?.takeIf { it.isNotEmpty() }
                ?.let { user.id to it }
        }
        val enumeratedUsers = listed.mapTo(mutableSetOf()) { it.first }
        val installed = listed.flatMap { (_, packages) -> packages.mapNotNull { it.userPackage() } }.toSet()
        val deleted =
            deletedUsers(recorded.users(), users.mapTo(mutableSetOf()) { it.id }, UserId.self(), Users::lookup)
        return FirewallEnumeration(installed, enumeratedUsers, deleted)
    }

    /**
     * The packages blocked with the firewall that are still installed, pruning stale records for apps uninstalled since
     * they were blocked.
     */
    fun readFirewallBlockedInstalled(): Set<UserPackage> {
        val recorded = readFirewallBlocked()
        val active = if (recorded.isEmpty()) recorded else stillInstalled(recorded)
        return if (active == recorded) active else pruneFirewallBlocked(recorded, active)
    }

    private fun stillInstalled(recorded: Set<UserPackage>): Set<UserPackage> {
        val enumeration = enumerateInstalled(recorded)
        return installedFirewallBlocked(
            recorded,
            enumeration.installed,
            enumeration.enumeratedUsers,
            enumeration.deletedUsers,
        )
    }

    private fun pruneFirewallBlocked(recorded: Set<UserPackage>, active: Set<UserPackage>): Set<UserPackage> =
        synchronized(firewallBlockedLock) {
            val current = readFirewallBlocked()
            val updated = applyFirewallPrune(current, recorded, active)
            if (updated.size != current.size) {
                ShizukuSettings.getPreferences().edit { putUserPackages(PREF_FIREWALL_BLOCKED, updated) }
            }
            updated
        }

    /** Writes down that this app has blocked or unblocked [app]. */
    internal fun rememberFirewallBlocked(
        app: UserPackage,
        blocked: Boolean,
    ) {
        synchronized(firewallBlockedLock) {
            val known = if (blocked) readFirewallBlocked() + app else readFirewallBlocked() - app
            ShizukuSettings.getPreferences().edit { putUserPackages(PREF_FIREWALL_BLOCKED, known) }
        }
    }

    /** Writes down whether [app] loses only mobile data. */
    internal fun rememberMobileOnly(app: UserPackage, mobileOnly: Boolean) {
        val known = readFirewallMobileOnly()
        ShizukuSettings.getPreferences().edit {
            putUserPackages(PREF_FIREWALL_MOBILE_ONLY, if (mobileOnly) known + app else known - app)
        }
    }
}

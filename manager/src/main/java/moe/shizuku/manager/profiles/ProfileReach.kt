package moe.shizuku.manager.profiles

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

private const val DIRECTORY_SEARCH = "managed_profile_contact_remote_search"

data class PhoneAccount(val name: String, val type: String)

/** [isConnected] when either copy may act on the other side. */
data class ConnectableApp(val packageName: String, val isConnected: Boolean)

/** What one side of the phone can reach of the other. Blocking. */
class ProfileReach(private val profile: UserId, private val shell: Shell = ShizukuShell) {
    /**
     * Apps with a copy on both sides that ask to be connected. Those that Android itself connects are left out. Null
     * when unreadable.
     */
    fun apps(context: Context, owner: String?): List<ConnectableApp>? {
        val copies = UserApps.installedCopies(context, PackageManager.GET_PERMISSIONS)
        // A side that could not be listed is missing as a whole.
        if (!copies.mapTo(mutableSetOf()) { it.app.user }.containsAll(listOf(PERSONAL, profile))) return null
        val asking = copies.filter { it.info.isInstalled() && it.info.asksToConnect() }.mapTo(mutableSetOf()) { it.app }
        val names = onBothSides(asking, profile) - setOfNotNull(owner)
        val both = names.flatMap { listOf(UserPackage(PERSONAL, it), UserPackage(profile, it)) }
        val connected = ConnectionShell(shell).allowed(both) ?: return null
        return names.map { name -> ConnectableApp(name, connected.any { it.packageName == name }) }
    }

    /** Accounts that are signed in on both sides, which can bring the same data to both. Null when unreadable. */
    fun sharedAccounts(): List<PhoneAccount>? {
        val accounts = parseAccounts(shell.output("dumpsys account") ?: return null)
        val personal = accounts[PERSONAL] ?: return null
        return (accounts[profile] ?: return null).filter(personal::contains)
    }

    /** Whether personal apps may search the directory of the work account's organization. Null when unreadable. */
    fun hasDirectorySearch(): Boolean? =
        when (shell.output("settings get ${profile.shellArg()} secure $DIRECTORY_SEARCH")) {
            "1" -> true
            "0",
            "null" -> false
            else -> null
        }

    fun setDirectorySearch(isAllowed: Boolean): Boolean {
        val value = if (isAllowed) 1 else 0
        return shell.ok("settings put ${profile.shellArg()} secure $DIRECTORY_SEARCH $value") &&
            hasDirectorySearch() == isAllowed
    }

    private fun PackageInfo.isInstalled(): Boolean =
        (applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_INSTALLED != 0

    private fun PackageInfo.asksToConnect(): Boolean {
        val asked = requestedPermissions.orEmpty()
        val flags = requestedPermissionsFlags ?: return false
        val isGranted =
            asked.indices.any {
                asked[it] in ACROSS_USERS && flags[it] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            }
        return Manifest.permission.INTERACT_ACROSS_PROFILES in asked && !isGranted
    }

    companion object {
        /** Whoever holds one of them needs no connection. */
        private val ACROSS_USERS =
            setOf(
                Manifest.permission.INTERACT_ACROSS_PROFILES,
                "android.permission.INTERACT_ACROSS_USERS",
                "android.permission.INTERACT_ACROSS_USERS_FULL",
            )

        internal fun onBothSides(copies: Set<UserPackage>, profile: UserId): List<String> =
            copies.filter { it.user == profile && it.copy(user = PERSONAL) in copies }.map { it.packageName }

        private val USER = Regex("User UserInfo\\{(\\d+):.*")
        private val ACCOUNT = Regex("Account \\{name=(.*), type=(.*)\\}")

        /** As `dumpsys account` lists them, by user. */
        internal fun parseAccounts(dump: String): Map<UserId, Set<PhoneAccount>> {
            val accounts = mutableMapOf<UserId, MutableSet<PhoneAccount>>()
            var user: UserId? = null
            for (line in dump.lineSequence().map(String::trim)) {
                USER.matchEntire(line)?.let { user = UserId(it.groupValues[1].toInt()) }
                val listed = user?.let { accounts.getOrPut(it, ::mutableSetOf) } ?: continue
                ACCOUNT.matchEntire(line)?.let { listed += PhoneAccount(it.groupValues[1], it.groupValues[2]) }
            }
            return accounts
        }
    }
}

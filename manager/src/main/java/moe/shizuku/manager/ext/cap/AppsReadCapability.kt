package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.userPackageOrOwn

/** Multi-user read-only installed app inventory backed by [UserApps] and [InstalledPackages]. */
class AppsReadCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.APPS_READ
    override val sliceName: String = "apps.read"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue =
        when (method) {
            "list_installed" -> listInstalled()
            "list_installed_copies" -> listInstalledCopies()
            "list_launchable" -> listLaunchable()
            else -> throw IllegalArgumentException("unknown apps.read method: $method")
        }

    private fun listInstalledCopies(): LuaValue {
        val pm = context.packageManager
        val copies = UserApps.installedCopies(context, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        val launcherless = InstalledPackages.launcherless(context, copies.map { it.info })
        val selfUser = UserId.self().value
        val knownUsers = Users.known.value
        val rows =
            copies.map { copy ->
                val pi = copy.info
                val ai = pi.applicationInfo
                val isSystem = ai != null && (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val disabled = ai != null && !ai.enabled
                val suspended = ai != null && (ai.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
                val removed = ai == null
                val hasLauncher = pi.packageName !in launcherless
                val userName = knownUsers[copy.app.user]?.name ?: copy.app.user.value.toString()
                LuaValue.map(
                    "package_name" to LuaValue.of(pi.packageName),
                    "user_id" to LuaValue.of(copy.app.user.value),
                    "user_name" to LuaValue.of(userName),
                    "own_user" to LuaValue.Bool(copy.app.user.value == selfUser),
                    "label" to LuaValue.of(appLabel(pm, pi)),
                    "system" to LuaValue.Bool(isSystem),
                    "disabled" to LuaValue.Bool(disabled),
                    "suspended" to LuaValue.Bool(suspended),
                    "removed" to LuaValue.Bool(removed),
                    "has_launcher" to LuaValue.Bool(hasLauncher),
                    "first_install_time" to LuaValue.of(pi.firstInstallTime),
                    "last_update_time" to LuaValue.of(pi.lastUpdateTime),
                )
            }
        return LuaValue.Array(rows)
    }

    private fun listLaunchable(): LuaValue {
        val pm = context.packageManager
        val rows =
            UserApps.launchablePerPackage(context).map { shared ->
                val pi = shared.info
                LuaValue.map(
                    "package_name" to LuaValue.of(pi.packageName),
                    "label" to LuaValue.of(appLabel(pm, pi)),
                    "also_in" to LuaValue.Array(shared.alsoIn.map { LuaValue.of(it.value) }),
                )
            }
        return LuaValue.Array(rows)
    }

    private fun listInstalled(): LuaValue {
        val pm = context.packageManager
        val installed = UserApps.installed(context, 0)
        val launcherless = InstalledPackages.launcherless(context, installed)
        val selfUser = UserId.self().value
        val apps =
            installed.map { pi ->
                val up = pi.userPackageOrOwn()
                val ai = pi.applicationInfo
                val isSystem = ai != null && (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val disabled = ai != null && !ai.enabled
                val hasLauncher = pi.packageName !in launcherless
                LuaValue.map(
                    "package_name" to LuaValue.of(pi.packageName),
                    "user_id" to LuaValue.of(up.user.value),
                    "own_user" to LuaValue.Bool(up.user.value == selfUser),
                    "label" to LuaValue.of(appLabel(pm, pi)),
                    "system" to LuaValue.Bool(isSystem),
                    "disabled" to LuaValue.Bool(disabled),
                    "has_launcher" to LuaValue.Bool(hasLauncher),
                )
            }
        return LuaValue.Array(apps)
    }
}

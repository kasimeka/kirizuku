package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.pm.ApplicationInfo
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.userPackageOrOwn

/** Multi-user read-only installed app inventory backed by [UserApps] and [InstalledPackages]. */
class AppsReadCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.APPS_READ
    override val sliceName: String = "apps.read"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue =
        when (method) {
            "list_installed" -> listInstalled()
            else -> throw IllegalArgumentException("unknown apps.read method: $method")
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

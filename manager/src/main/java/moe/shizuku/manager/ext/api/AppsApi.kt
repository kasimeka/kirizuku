package moe.shizuku.manager.ext.api

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.ui.userName
import moe.shizuku.manager.users.userPackageOrOwn

internal fun appsApi(app: Context): ApiNamespace =
    apiNamespace("apps") {
        on("installed") {
            val request = args.page(LIST_ROWS_MAX)
            val installed = UserApps.installed(app, 0).sortedBy { it.packageName }
            val launcherless = InstalledPackages.launcherless(app, installed)
            val users = Users.known.value
            installed.pageOf(request) { info ->
                val copy = info.userPackageOrOwn()
                copy.lua(
                    "user_name" to userName(app.resources, copy.user, users[copy.user]?.name).lua(),
                    "own_user" to (copy.user == UserId.self()).lua(),
                    "label" to appLabel(app.packageManager, info).lua(),
                    "system" to info.has(ApplicationInfo.FLAG_SYSTEM).lua(),
                    "disabled" to info.isDisabled().lua(),
                    "has_launcher" to (info.packageName !in launcherless).lua(),
                )
            }
        }
        on("copies") {
            val request = args.page(LIST_ROWS_MAX)
            val copies =
                UserApps.installedCopies(app, 0).sortedWith(compareBy({ it.app.packageName }, { it.app.user.value }))
            val launcherless = InstalledPackages.launcherless(app, copies.map { it.info })
            val users = Users.known.value
            copies.pageOf(request) { copy ->
                val info = copy.info
                copy.app.lua(
                    "user_name" to userName(app.resources, copy.app.user, users[copy.app.user]?.name).lua(),
                    "own_user" to (copy.app.user == UserId.self()).lua(),
                    "label" to appLabel(app.packageManager, info).lua(),
                    "system" to info.has(ApplicationInfo.FLAG_SYSTEM).lua(),
                    "disabled" to info.isDisabled().lua(),
                    "suspended" to info.has(ApplicationInfo.FLAG_SUSPENDED).lua(),
                    "removed" to (!info.has(ApplicationInfo.FLAG_INSTALLED)).lua(),
                    "has_launcher" to (info.packageName !in launcherless).lua(),
                    "first_install_time" to info.firstInstallTime.lua(),
                    "last_update_time" to info.lastUpdateTime.lua(),
                )
            }
        }
        appActions(app)
        on("launchable") {
            paged("apps.launchable", LIST_ROWS_MAX, { UserApps.launchablePerPackage(app) }) { shared ->
                record(
                    "package_name" to shared.info.packageName.lua(),
                    "label" to appLabel(app.packageManager, shared.info).lua(),
                    "also_in" to shared.alsoIn.lua { it.value.lua() },
                )
            }
        }
    }

private fun PackageInfo.has(flag: Int): Boolean = applicationInfo?.let { it.flags and flag != 0 } == true

private fun PackageInfo.isDisabled(): Boolean = applicationInfo?.enabled == false

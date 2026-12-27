package moe.shizuku.manager.manage

import android.content.Context
import android.content.pm.PackageManager
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.ORIGINAL_PACKAGE_NAME
import moe.shizuku.manager.utils.STUB_TARGET_META_DATA

/** Android's own app that every command of kirizuku runs as. */
private const val SHELL_PACKAGE = "com.android.shell"

/** What a package says of itself, whatever it is called. */
internal data class PackageMarks(val applicationClass: String?, val opensOwnApp: Boolean)

/**
 * kirizuku under any package name, hidden or not, the apps that its extensions have of their own, and the shell app. An
 * app that only claims to be one of them gains nothing: it is then managed with the other permission.
 */
internal fun isOwnApp(packageName: String, own: String, marks: PackageMarks?): Boolean =
    packageName in setOf(own, ORIGINAL_PACKAGE_NAME, SHELL_PACKAGE) ||
        marks?.opensOwnApp == true ||
        marks?.applicationClass == ShizukuApplication::class.java.name

internal fun isOwnApp(context: Context, app: UserPackage): Boolean {
    val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_UNINSTALLED_PACKAGES
    val info = InstalledPackages.one(context, app, flags)?.applicationInfo
    val marks = info?.let { PackageMarks(it.className, it.metaData?.containsKey(STUB_TARGET_META_DATA) == true) }
    return isOwnApp(app.packageName, context.packageName, marks)
}

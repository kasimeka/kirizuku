package moe.shizuku.manager.ext.api

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import moe.shizuku.manager.ext.apps.uninstallReview
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.lockdown.Lockdowns
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.AppChange
import moe.shizuku.manager.manage.AppStateChanges
import moe.shizuku.manager.manage.Freeze
import moe.shizuku.manager.manage.PackageTools
import moe.shizuku.manager.manage.StandbyBucket
import moe.shizuku.manager.manage.isOwnApp
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.ShizukuShell

/** What the user can do to an app on its own page, for many apps at once. */
internal fun ApiNamespaceBuilder.appActions(app: Context) {
    val needs: ApiNeeds = {
        args.apps().mapTo(mutableSetOf()) {
            if (isOwnApp(app, it)) Capability.APPS_MANAGE_KIRIZUKU else Capability.APPS_MANAGE
        }
    }
    on("background") {
        requireShizuku()
        paged("apps.background", LIST_ROWS_MAX, { backgroundRows(app) }) { row ->
            row.app.lua("limit" to row.limit?.id?.lua(), "battery_exempt" to row.isBatteryExempt.lua())
        }
    }
    on("open_settings") {
        openSettings(app, args.app())
        LuaValue.Nil
    }
    onNeeding("set_frozen", needs) {
        val how = args.choiceOrNull("how", Freeze.entries) { it.id } ?: Freeze.SUSPEND
        val isFrozen = args.flag("frozen")
        changeEach(app, "set_frozen", args.apps()) {
            // A lockdown suspends apps too, and only the phone's owner ends that.
            val isLocked = it in Lockdowns.current.value?.suspended.orEmpty()
            if (isFrozen) PackageTools.freeze(app, it, how) else !isLocked && PackageTools.unfreeze(app, it)
        }
    }
    onNeeding("set_background_limit", needs) {
        val limit = args.choice("limit", StandbyBucket.entries.filter { it.settable }) { it.id }
        changeEach(app, "set_background_limit", args.apps()) { PackageTools.setBucket(it, limit) }
    }
    onNeeding("set_battery_exempt", needs) {
        val isExempt = args.flag("exempt")
        changeEach(app, "set_battery_exempt", args.apps()) {
            PackageTools.setBatteryUnrestricted(it.packageName, isExempt)
        }
    }
    onNeeding("restore", needs) { changeEach(app, "restore", args.apps()) { PackageTools.restoreSystemApp(app, it) } }
    onNeeding("uninstall", needs) {
        requireShizuku()
        val keepsData = args.flagOrNull("keep_data") == true
        val installed = args.apps().mapNotNull { copy -> InstalledPackages.one(app, copy, 0)?.let { copy to it } }
        if (installed.isEmpty()) refuse(ApiErrorCode.NOT_FOUND, "none of these apps is installed")
        val allowed = reviewed(uninstallReview(installed.toMap(), keepsData))
        changeEachOrSayWhy(app, "uninstall", allowed) { PackageTools.uninstallForUser(app, it, keepsData) }
    }
}

private data class BackgroundRow(val app: UserPackage, val limit: StandbyBucket?, val isBatteryExempt: Boolean)

private fun backgroundRows(app: Context): List<BackgroundRow> {
    val copies = UserApps.installedCopies(app, 0).map { it.app }
    val limits = copies.mapTo(mutableSetOf()) { it.user }.associateWith { PackageTools.readBuckets(it) }
    val exempt = PackageTools.readBatteryUnrestricted()
    return copies.map { BackgroundRow(it, limits[it.user]?.get(it.packageName), it.packageName in exempt) }
}

/** kirizuku itself comes last: what is done to it can end this process. */
private fun ApiCall.changeEach(
    app: Context,
    method: String,
    apps: Set<UserPackage>,
    change: (UserPackage) -> Boolean,
): LuaValue = changeEachOrSayWhy(app, method, apps) { if (change(it)) Done else AppChange.Refused(reason = null) }

private fun ApiCall.changeEachOrSayWhy(
    app: Context,
    method: String,
    apps: Set<UserPackage>,
    change: (UserPackage) -> AppChange,
): LuaValue {
    requireShizuku()
    val outcomes = apps.sortedBy { isOwnApp(app, it) }.associateWith(change)
    val done = outcomes.filterValues { it is Done }.keys
    val failed = outcomes.keys - done
    Log.event(
        ExtensionEvent(
            APPS_CHANGED,
            extension = context.extensionId.value,
            method = "apps.$method",
            detail = "${done.size} done, ${failed.size} failed",
        )
    )
    AppStateChanges.happened()
    if (done.isEmpty()) {
        val reason = outcomes.values.firstNotNullOfOrNull { (it as? AppChange.Refused)?.reason }
        refuse(ApiErrorCode.FAILED, listOfNotNull("Android did not do it for any of them", reason).joinToString(": "))
    }
    return record("done" to done.lua { it.lua() }, "failed" to failed.lua { it.lua() })
}

/** Only the shell can open the page of another user's copy. */
private fun openSettings(app: Context, copy: UserPackage) {
    if (InstalledPackages.one(app, copy, 0) == null) {
        refuse(ApiErrorCode.NOT_FOUND, "${copy.packageName} is not installed")
    }
    val action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
    if (copy.isOwn()) {
        val page = Intent(action, Uri.fromParts("package", copy.packageName, null))
        app.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } else {
        requireShizuku()
        val isOpen = ShizukuShell.ok("am start ${copy.user.shellArg()} -a $action -d package:${copy.packageName}")
        if (!isOpen) refuse(ApiErrorCode.FAILED, "Android did not open the page")
    }
}

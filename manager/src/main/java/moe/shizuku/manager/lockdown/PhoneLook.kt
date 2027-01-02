package moe.shizuku.manager.lockdown

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserApps

/** What a lockdown has to know about the phone. */
internal object PhoneLook {
    private val SYSTEM =
        setOf(
            "android",
            "com.android.systemui",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.incallui",
            "com.android.emergency",
            "com.android.shell",
        )
    private val STORES = setOf("com.android.vending")

    /** Blocking. Every user's apps, which needs Shizuku. */
    fun apps(context: Context): PhoneApps {
        val copies = UserApps.installedCopies(context, 0)
        val launchable = InstalledPackages.launchableByUser(copies.mapTo(mutableSetOf()) { it.app.user })
        return PhoneApps(
            launchable =
                copies.map { it.app }.filterTo(mutableSetOf()) { it.packageName in launchable[it.user].orEmpty() },
            suspended =
                copies
                    .filter { (it.info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SUSPENDED != 0 }
                    .mapTo(mutableSetOf()) { it.app },
            needed = harmless(context) + home(context) + keyboards(context),
        )
    }

    fun stores(context: Context): Set<String> =
        STORES + context.handlersOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MARKET))

    fun unsuspendable(context: Context): Unsuspendable {
        val app = Uri.fromParts("package", context.packageName, null)
        val harmless = harmless(context)
        val guarded =
            listOf(
                    Intent(Settings.ACTION_SETTINGS),
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app),
                    Intent(Settings.ACTION_APPLICATION_SETTINGS),
                    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                    Intent(Intent.ACTION_DELETE, app),
                )
                .flatMapTo(mutableSetOf()) { context.handlersOf(it) }
        return Unsuspendable(guarded = guarded - harmless, harmless = harmless)
    }

    /** Calls, alarms and the system's own windows, with kirizuku, whose screens have a guard of their own. */
    private fun harmless(context: Context): Set<String> =
        SYSTEM +
            context.packageName +
            listOfNotNull(context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage) +
            context.handlersOf(Intent(AlarmClock.ACTION_SHOW_ALARMS)) +
            context.handlersOf(Intent(Intent.ACTION_DIAL)) +
            context.handlersOf(Intent(PERMISSION_REQUEST))

    private fun home(context: Context): Set<String> =
        context.handlersOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))

    /** Without one nobody could type a PIN. */
    private fun keyboards(context: Context): Set<String> =
        context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList.orEmpty().mapTo(
            mutableSetOf()
        ) {
            it.packageName
        }

    private fun Context.handlersOf(intent: Intent): Set<String> =
        packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL).mapTo(mutableSetOf()) {
            it.activityInfo.packageName
        }

    private const val PERMISSION_REQUEST = "android.content.pm.action.REQUEST_PERMISSIONS"
}

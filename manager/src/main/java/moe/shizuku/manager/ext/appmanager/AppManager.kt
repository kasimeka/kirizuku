package moe.shizuku.manager.ext.appmanager

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.app.ExtensionAppPrompt
import moe.shizuku.manager.ext.cap.ExtensionPrefs
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.ui.applist.forgetAppLists

/** The extension that manages apps, and what the app does for it while its screens are closed. */
internal object AppManager {
    val ID: ExtensionId = id("app-manager")

    /** The one of [REPLACED] that had an app of its own. */
    val INSTALLER: ExtensionId = id("install")

    /** The extensions whose place it took. */
    private val REPLACED: List<ExtensionId> =
        listOf("appops", "firewall", "forcedark", "mergesplits", "rotation").map(::id) + INSTALLER

    /** Those that were on when App manager was turned off; absent while it is on. */
    private const val KEY_PAUSED = "app_manager_paused"

    private fun id(name: String): ExtensionId = requireNotNull(ExtensionId.parse(name))

    private fun prefs(): SharedPreferences = ShizukuSettings.getPreferences()

    fun isOn(): Boolean = ExtensionHost.store().isEnabled(ID)

    /** Whether what is stored under [name] changes each time App manager is turned on or off, after the fact. */
    internal fun isStoredUnder(name: String): Boolean = name == KEY_PAUSED

    /** The extension to open for [asked], which an app from before the change may still name. */
    fun inPlaceOf(asked: ExtensionId): ExtensionId = if (asked in REPLACED) ID else asked

    /** Off lets go of everything that it keeps in force; on puts back what was in force then. */
    fun switched(context: Context, on: Boolean) {
        val paused = prefs().getStringSet(KEY_PAUSED, null)
        if (on) {
            AppManagerFeature.entries.filter { it.name in paused.orEmpty() }.forEach { it.set(context, true) }
            prefs().edit { remove(KEY_PAUSED) }
        } else if (paused == null) {
            val running = AppManagerFeature.entries.filter { it.isOn() }
            pause(running)
            running.forEach { it.set(context, false) }
        }
    }

    private fun pause(features: List<AppManagerFeature>) =
        prefs().edit { putStringSet(KEY_PAUSED, features.map { it.name }.toSet()) }

    /** Takes over from the extensions it replaced: after an update, and after a restore of an older backup. */
    fun carryOver(context: Context) {
        val store = ExtensionHost.store(context)
        ExtensionHost.permissions(context).replace(REPLACED, ID)
        ExtensionAppPrompt(context).replace(INSTALLER, ID)
        if (!store.replace(REPLACED, ID)) return
        REPLACED.forEach { old ->
            ExtensionPrefs.clearData(context, old)
            forgetAppLists(old)
        }
        // Each was turned off with its extension, so it is what turning App manager on has to put back.
        if (!store.isEnabled(ID)) pause(AppManagerFeature.entries.filter { it.startsOn })
    }
}

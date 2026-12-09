package moe.shizuku.manager.manage

import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PackageName
import moe.shizuku.manager.utils.runShellCommand

/**
 * Holds the device-wide force-dark switches on while a listed app is in front. All five vendor variants are written at
 * once, since which a phone reads is unknowable:
 *
 *     debug.hwui.force_dark              the platform property (setprop needs the shell)
 *     global force_dark_mode_on          DarkSwitch's fallback
 *     secure hwui_force_dark             Samsung One UI
 *     secure aosp_force_dark_mode        AOSP-shaped builds, OxygenOS
 *     secure op_force_dark_entire_world  OxygenOS
 *
 * Apps targeting API 29+ and Material themes opt out, so on modern phones only the system dark theme fallback works.
 */
object ForceDark {

    private const val PREF_ENABLED = "force_dark_enabled"
    private const val PREF_APPS = "force_dark_apps"
    private const val PREF_SYSTEM_THEME = "force_dark_system_theme"

    private fun prefs() = ShizukuSettings.getPreferences()

    fun isEnabled(): Boolean = prefs().getBoolean(PREF_ENABLED, false)

    fun setEnabled(enabled: Boolean) {
        prefs().edit { putBoolean(PREF_ENABLED, enabled) }
    }

    fun apps(): Set<String> = prefs().getStringSet(PREF_APPS, emptySet()).orEmpty().toSet()

    fun setForced(packageName: String, forced: Boolean) {
        if (packageName.isBlank()) return
        val apps = if (forced) apps() + packageName else apps() - packageName
        prefs().edit { putStringSet(PREF_APPS, apps) }
    }

    fun hasWorkToDo(): Boolean = isEnabled() && apps().isNotEmpty()

    /** Separate: this darkens the whole phone. */
    fun usesSystemTheme(): Boolean = prefs().getBoolean(PREF_SYSTEM_THEME, false)

    fun setUsesSystemTheme(on: Boolean) {
        prefs().edit { putBoolean(PREF_SYSTEM_THEME, on) }
    }

    /** The switches are read at app start. */
    fun restart(packageName: String) {
        if (packageName.isBlank()) return
        runShellCommand("am force-stop $packageName")
        Log.event(HidingEvent(HidingWhat.FORCE_DARK_RESTARTED, app = PackageName(packageName)))
    }
}

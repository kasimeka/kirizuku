package moe.shizuku.manager.manage

import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.runShellCommand

/** What is held is on disk, so whichever process makes the next pass can let go. */
object ForceDarkHold {

    private const val TAG = "ForceDark"

    private const val PREF_SAVED_NIGHT_MODE = "force_dark_saved_night_mode"

    private fun prefs() = ShizukuSettings.getPreferences()

    /** One round trip: a switch landing late lands after the app has drawn. */
    internal fun switches(on: Boolean): String {
        val value = if (on) "1" else "0"
        return "setprop debug.hwui.force_dark " +
            (if (on) "true" else "false") +
            "; " +
            "settings put global force_dark_mode_on $value; " +
            "settings put secure hwui_force_dark $value; " +
            "settings put secure aosp_force_dark_mode $value; " +
            "settings put secure op_force_dark_entire_world $value"
    }

    private fun savedNightMode(): String? = prefs().getString(PREF_SAVED_NIGHT_MODE, null)?.takeIf { it.isNotBlank() }

    private fun hasSavedTheme(): Boolean = savedNightMode() != null

    internal fun nightModeArgument(value: String): String =
        when (value.trim()) {
            "2" -> "yes"
            "1" -> "no"
            else -> "auto"
        }

    private const val PREF_APPLIED = "force_dark_applied"

    fun isApplied(): Boolean = prefs().getBoolean(PREF_APPLIED, false)

    fun applyFor(foreground: String?) {
        val wanted = ForceDark.hasWorkToDo() && foreground != null && foreground in ForceDark.apps()
        if (wanted == isApplied()) return
        apply(wanted)
    }

    private fun apply(on: Boolean) {
        val theme = if (ForceDark.usesSystemTheme()) systemTheme(on) else ""
        Diag.info(
            TAG,
            if (on) "forcing dark${if (ForceDark.usesSystemTheme()) " (and the system theme)" else ""}"
            else "letting go",
        )
        runShellCommand(switches(on) + theme)
        prefs().edit { putBoolean(PREF_APPLIED, on) }
    }

    private fun systemTheme(on: Boolean): String = if (on) holdTheme() else releaseTheme()

    private fun holdTheme(): String {
        // Only the first time, or "dark" would be saved as the value to go back to.
        if (!hasSavedTheme()) {
            val current = runShellCommand("settings get secure ui_night_mode")?.trim()
            if (!current.isNullOrBlank() && current != "null") {
                prefs().edit { putString(PREF_SAVED_NIGHT_MODE, current) }
            }
        }
        return "; cmd uimode night yes"
    }

    private fun releaseTheme(): String {
        val saved = savedNightMode() ?: return ""
        prefs().edit { remove(PREF_SAVED_NIGHT_MODE) }
        return "; cmd uimode night " + nightModeArgument(saved)
    }

    /** Only when this app holds it. */
    fun restore() {
        if (!isApplied() && !hasSavedTheme()) return
        apply(false)
    }

    fun restoreAlways() = apply(false)
}

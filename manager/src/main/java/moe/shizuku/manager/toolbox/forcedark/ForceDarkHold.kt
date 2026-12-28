package moe.shizuku.manager.toolbox.forcedark

import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.HidingEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.utils.runShellCommand

/** What is held is on disk, so whichever process makes the next pass can let go. */
object ForceDarkHold {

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

    /** Printed after the last command: an answer without it was cut off. */
    private const val DONE = "switched"

    /** What is on hold now, which only an app that takes over on this phone can let go of. */
    internal val KEY_RULES: List<KeyRule> =
        listOf(KeyRule.Keys(setOf(PREF_APPLIED, PREF_SAVED_NIGHT_MODE), Keeping.PRIVATE))

    fun isApplied(): Boolean = prefs().getBoolean(PREF_APPLIED, false)

    fun applyFor(foreground: String?) {
        val wanted = ForceDark.hasWorkToDo() && foreground != null && foreground in ForceDark.apps()
        if (wanted == isApplied()) return
        apply(wanted)
    }

    private fun apply(on: Boolean) {
        Log.event(HidingEvent(if (on) FORCE_DARK_ON else FORCE_DARK_OFF))
        val commands = listOfNotNull(switches(on), if (on) null else releaseTheme(), "echo $DONE")
        // Without an answer it stands as it was, and the next pass tries again.
        if (runShellCommand(commands.joinToString("; "))?.endsWith(DONE) != true) return
        prefs().edit {
            putBoolean(PREF_APPLIED, on)
            if (!on) remove(PREF_SAVED_NIGHT_MODE)
        }
    }

    /** A system dark theme held by an earlier version, which also darkened the system theme, is let go once. */
    private fun releaseTheme(): String? = savedNightMode()?.let { "cmd uimode night " + nightModeArgument(it) }

    /** Only when this app holds it. */
    fun restore() {
        if (!isApplied() && !hasSavedTheme()) return
        apply(false)
    }

    fun restoreAlways() = apply(false)
}

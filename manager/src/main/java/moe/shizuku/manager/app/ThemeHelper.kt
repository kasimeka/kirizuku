package moe.shizuku.manager.app

import android.content.Context
import android.os.Build
import androidx.annotation.StyleRes
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.EnvironmentUtils
import rikka.core.util.ResourceUtils

object ThemeHelper {

    private const val THEME_DEFAULT = "DEFAULT"
    private const val THEME_BLACK = "BLACK"
    private const val THEME_BLACK_BACKGROUND = "BLACK_BACKGROUND"

    private fun isBlackNightTheme(): Boolean =
        ShizukuSettings.getPreferences()
            .getBoolean(ShizukuSettings.Keys.KEY_BLACK_NIGHT_THEME, EnvironmentUtils.isWatch())

    private fun isAmoledBackgroundOnly(): Boolean =
        ShizukuSettings.getPreferences().getBoolean(ShizukuSettings.Keys.KEY_AMOLED_BACKGROUND_ONLY, false)

    fun isUsingSystemColor(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ShizukuSettings.getPreferences().getBoolean(ShizukuSettings.Keys.KEY_USE_SYSTEM_COLOR, true)

    fun getTheme(context: Context): String =
        if (isBlackNightTheme() && ResourceUtils.isNightMode(context.resources.configuration)) {
            if (isAmoledBackgroundOnly()) THEME_BLACK_BACKGROUND else THEME_BLACK
        } else {
            ShizukuSettings.getPreferences().getString(ShizukuSettings.Keys.KEY_LIGHT_THEME, THEME_DEFAULT)
                ?: THEME_DEFAULT
        }

    @StyleRes
    fun getThemeStyleRes(context: Context): Int =
        when (getTheme(context)) {
            THEME_BLACK -> R.style.ThemeOverlay_Black
            THEME_BLACK_BACKGROUND -> R.style.ThemeOverlay_Black_Background
            else -> R.style.ThemeOverlay
        }
}

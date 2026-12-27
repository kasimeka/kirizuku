package moe.shizuku.manager.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.core.graphics.toColorInt
import androidx.core.view.WindowInsetsControllerCompat
import com.materialkolor.Contrast
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.rememberDynamicColorScheme
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.EnvironmentUtils

/** Matches the XML theme's primaryColor. */
private val BrandColor = Color(0xFF3F51B5)

const val DEFAULT_ACCENT_COLOR = "#3F51B5"

/**
 * Cards and page are one colour in the pure black scheme, so surfaces outline themselves (see
 * [moe.shizuku.manager.ui.component.SegmentedColumn]).
 */
val LocalAmoledTheme = staticCompositionLocalOf { false }

/** A remote's D-pad replaces the thumb-placed controls, chiefly the floating tab bar. */
val LocalTelevision = staticCompositionLocalOf { false }

/** A watch scales the phone layout down to fit. */
val LocalWatch = staticCompositionLocalOf { false }

private const val WATCH_TARGET_WIDTH_DP = 350f

private const val VEIL_ALPHA = 0.4f

/** Below this, text stops being readable on the smallest watch. */
private const val WATCH_MIN_SCALE = 0.65f

/** The stock focused layer is near invisible from a sofa, so a TV raises it. */
// The replacement constructors take a focus style but no alpha, so there is no other way to raise the focused layer.
@Suppress("DEPRECATION")
private val TelevisionRipple =
    RippleConfiguration(
        rippleAlpha =
            RippleAlpha(
                draggedAlpha = 0.16f,
                focusedAlpha = 0.32f,
                hoveredAlpha = 0.08f,
                pressedAlpha = 0.10f,
            )
    )

private data class HighContrastRoles(
    val foreground: Color,
    val onSurfaceVariant: Color,
    val outline: Color,
    val outlineVariant: Color,
)

private val HighContrastDark =
    HighContrastRoles(
        foreground = Color.White,
        onSurfaceVariant = Color(0xFFE6E6E6),
        outline = Color(0xFFBDBDBD),
        outlineVariant = Color(0xFF8C8C8C),
    )

private val HighContrastLight =
    HighContrastRoles(
        foreground = Color.Black,
        onSurfaceVariant = Color(0xFF1A1A1A),
        outline = Color(0xFF3A3A3A),
        outlineVariant = Color(0xFF6B6B6B),
    )

private enum class Blackness {
    Off,
    Full,
    BackgroundOnly,
}

/** Bumped when a theme preference changes, so the theme re-reads the prefs. */
object ThemeState {
    var version by mutableIntStateOf(0)
        private set

    fun refresh() {
        version++
    }
}

@Composable
fun ShizukuTheme(content: @Composable () -> Unit) {
    ThemeState.version

    val alreadyWatch = LocalWatch.current
    val watch = remember { EnvironmentUtils.isWatch() }
    val density = watchDensity(scale = watch && !alreadyWatch)
    val prefs = ShizukuSettings.getPreferences()

    val darkTheme =
        when (ShizukuSettings.getNightMode()) {
            ShizukuSettings.NIGHT_MODE_NO -> false
            ShizukuSettings.NIGHT_MODE_YES -> true
            else -> isSystemInDarkTheme()
        }
    val blackness = readBlackness(prefs, darkTheme)
    val highContrast = prefs.getBoolean(ShizukuSettings.Keys.KEY_HIGH_CONTRAST, false)
    val colorScheme =
        baseColorScheme(prefs, darkTheme, blackness, highContrast).withBlackness(blackness).let {
            if (highContrast) it.withHighContrast(if (darkTheme) HighContrastDark else HighContrastLight) else it
        }

    SystemBarAppearance(darkTheme)

    val television = remember { EnvironmentUtils.isTelevision() }

    CompositionLocalProvider(
        LocalDensity provides density,
        LocalWatch provides (alreadyWatch || watch),
        LocalAmoledTheme provides (blackness != Off),
        LocalTelevision provides television,
        LocalRippleConfiguration provides if (television) TelevisionRipple else LocalRippleConfiguration.current,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            content = content,
        )
    }
}

/** On a watch, scaled to fit a phone layout; [scale] is false for the inner theme, which is already scaled. */
@Composable
private fun watchDensity(scale: Boolean): Density {
    val inherited = LocalDensity.current
    val widthDp = LocalWindowInfo.current.containerDpSize.width.value
    val densityScale = if (scale && widthDp > 0) (widthDp / WATCH_TARGET_WIDTH_DP).coerceIn(WATCH_MIN_SCALE, 1f) else 1f
    return if (densityScale == 1f) inherited else Density(inherited.density * densityScale, inherited.fontScale)
}

private fun readBlackness(prefs: SharedPreferences, darkTheme: Boolean): Blackness =
    when {
        !darkTheme || !prefs.getBoolean(ShizukuSettings.Keys.KEY_BLACK_NIGHT_THEME, false) -> Off
        prefs.getBoolean(ShizukuSettings.Keys.KEY_AMOLED_BACKGROUND_ONLY, false) -> BackgroundOnly
        else -> Full
    }

/**
 * The system's scheme taken whole, so apps that rewrite its roles (ColorBlendr) are matched; else one from the seed.
 */
@Composable
private fun baseColorScheme(
    prefs: SharedPreferences,
    darkTheme: Boolean,
    blackness: Blackness,
    highContrast: Boolean,
): ColorScheme {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && prefs.usesSystemColor()) {
        val context = LocalContext.current
        return if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    // A fixed seed avoids a washed-out grey palette on a desaturated wallpaper.
    return rememberDynamicColorScheme(
        seedColor = prefs.accentColor(),
        isDark = darkTheme,
        // material-kolor's AMOLED option blacks every surface, so background-only does not get it.
        isAmoled = blackness == Full,
        style = prefs.paletteStyle(),
        contrastLevel = if (highContrast) Contrast.High.value else Contrast.Default.value,
        specVersion = ColorSpec.SpecVersion.SPEC_2021,
    )
}

private fun SharedPreferences.accentColor(): Color =
    parseAccentColor(getString(ShizukuSettings.Keys.KEY_ACCENT_COLOR, DEFAULT_ACCENT_COLOR) ?: DEFAULT_ACCENT_COLOR)

private fun SharedPreferences.paletteStyle(): PaletteStyle =
    PaletteStyle.entries.firstOrNull { it.name == getString(ShizukuSettings.Keys.KEY_PALETTE_STYLE, null) }
        ?: PaletteStyle.TonalSpot

private fun SharedPreferences.usesSystemColor(): Boolean = getBoolean(ShizukuSettings.Keys.KEY_USE_SYSTEM_COLOR, true)

/** What is drawn over other apps, with no screen of the app around it, as ARGB. */
internal data class OverlayColors(val veil: Int, val text: Int, val textEdge: Int)

/** The app's own colours as its screens have them now. */
internal fun overlayColors(context: Context): OverlayColors {
    val prefs = ShizukuSettings.getPreferences()
    val isDark =
        when (ShizukuSettings.getNightMode()) {
            ShizukuSettings.NIGHT_MODE_NO -> false
            ShizukuSettings.NIGHT_MODE_YES -> true
            else ->
                context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
        }
    val scheme =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && prefs.usesSystemColor()) {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            dynamicColorScheme(
                seedColor = prefs.accentColor(),
                isDark = isDark,
                isAmoled = false,
                style = prefs.paletteStyle(),
                specVersion = ColorSpec.SpecVersion.SPEC_2021,
            )
        }
    return OverlayColors(
        // The outline is a grey of middling lightness, so it shows on black and on white.
        veil = scheme.outline.copy(alpha = VEIL_ALPHA).toArgb(),
        text = scheme.primary.toArgb(),
        textEdge = scheme.onPrimary.toArgb(),
    )
}

/**
 * Full black spreads across every surface role, since cards and the bar use container roles. Outlines are then all that
 * tells a card from the page, and Material's fainter one is too dark on black to be seen (WCAG asks for 3:1).
 */
internal fun ColorScheme.pureBlack(): ColorScheme =
    copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceBright = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color.Black,
        surfaceContainer = Color.Black,
        surfaceContainerHigh = Color.Black,
        surfaceContainerHighest = Color.Black,
        outlineVariant = lerp(outlineVariant, outline, OUTLINE_ON_BLACK),
    )

private const val OUTLINE_ON_BLACK = 0.5f

private fun ColorScheme.withBlackness(blackness: Blackness): ColorScheme =
    when (blackness) {
        Off -> this
        BackgroundOnly -> copy(background = Color.Black)
        Full -> pureBlack()
    }

private fun ColorScheme.withHighContrast(roles: HighContrastRoles): ColorScheme =
    copy(
        onBackground = roles.foreground,
        onSurface = roles.foreground,
        onSurfaceVariant = roles.onSurfaceVariant,
        outline = roles.outline,
        outlineVariant = roles.outlineVariant,
    )

/** Bar icons follow the app's theme, or a white in-app theme gets light icons on a white bar. */
@Composable
private fun SystemBarAppearance(darkTheme: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    LaunchedEffect(darkTheme) {
        val window = view.context.findActivity()?.window ?: return@LaunchedEffect
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
    }
}

private fun parseAccentColor(hex: String): Color = runCatching { Color(hex.toColorInt()) }.getOrDefault(BrandColor)

private fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return context as? Activity
}

package moe.shizuku.manager.authorization

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Window

/** Hides non-system overlay windows (API 31+) and rejects obscured touches to block tapjacking. */
internal fun Window.enableOverlayProtection() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setHideOverlayWindows(true)
    }
    decorView.filterTouchesWhenObscured = true
}

internal fun Window.disableOverlayProtection() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setHideOverlayWindows(false)
    }
    decorView.filterTouchesWhenObscured = false
}

internal tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

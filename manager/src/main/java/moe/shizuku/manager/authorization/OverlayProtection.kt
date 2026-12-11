package moe.shizuku.manager.authorization

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Window

/**
 * Hides non-system overlay windows (API 31+) and rejects obscured touches (all APIs) on sensitive
 * permission and grant windows to block tapjacking.
 */
internal fun Window.setOverlayProtection(enabled: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setHideOverlayWindows(enabled)
    }
    decorView.filterTouchesWhenObscured = enabled
}

internal tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

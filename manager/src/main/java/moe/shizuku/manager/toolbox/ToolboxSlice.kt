package moe.shizuku.manager.toolbox

import androidx.annotation.StringRes
import moe.shizuku.manager.log.HidingWhat

/** Shell commands, so every call is off the main thread. */
interface ForegroundHold {
    fun hasWork(): Boolean

    /** [foreground] is the package in front, or null when it could not be read. */
    fun applyFor(foreground: String?)

    fun restore()

    /** Logged when a pass of [applyFor] or [restore] throws. */
    val passFailed: HidingWhat

    /** The watch's notification while nothing else is being watched for. */
    fun notice(): WatchNotice
}

data class WatchNotice(@param:StringRes val title: Int, @param:StringRes val text: Int)

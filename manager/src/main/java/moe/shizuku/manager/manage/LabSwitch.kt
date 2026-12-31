package moe.shizuku.manager.manage

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import moe.shizuku.manager.R

/**
 * A whole-feature switch for tiles and widgets, delegating to its owner so it acts exactly like the in-app one. The
 * app's own are [CoreSwitch]; a Lua extension brings its own (ExtensionLabSwitch).
 */
interface LabSwitch {
    /** Carried by [ACTION_CHANGED], so it does not change. */
    val name: String

    @get:StringRes val label: Int

    val image: ImageVector

    /** Null when nothing could be asked. A change under way reads as the state it is heading for. */
    fun isOn(): Boolean?

    /** What asks the user before the switch goes off, in place of [apply]; null when it goes off at a tap. */
    fun offQuestion(context: Context): Intent? = null

    /** The state to show afterwards, or null. Off the main thread: some run shell commands or a whole start. */
    fun apply(context: Context, on: Boolean): Boolean?

    fun toggle(context: Context, current: Boolean?): Boolean? = apply(context, tapTurnsOn(current))

    /** A toast, since the shade may close under the tap. Null says it could not be moved. */
    fun announce(context: Context, on: Boolean?) {
        val text =
            context.getString(
                when (on) {
                    true -> R.string.lab_switch_is_on
                    false -> R.string.lab_switch_is_off
                    null -> R.string.lab_switch_could_not_change
                },
                context.getString(label),
            )

        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
        }
    }

    /** Shared by tile and widget so they cannot contradict each other. */
    enum class Look(@param:StringRes val label: Int) {
        ON(R.string.on),
        OFF(R.string.off),
        UNKNOWN(R.string.lab_state_unavailable);

        companion object {
            fun of(on: Boolean?): Look =
                when (on) {
                    true -> ON
                    false -> OFF
                    null -> UNKNOWN
                }
        }
    }

    companion object {
        const val ACTION_CHANGED = "moe.shizuku.manager.action.LAB_SWITCH_CHANGED"

        /** [LabSwitch.name]. */
        const val EXTRA_SWITCH = "moe.shizuku.manager.extra.LAB_SWITCH"

        /** Unknown counts as off: a redacted setting is unreadable with the server stopped, but still writable. */
        internal fun tapTurnsOn(current: Boolean?): Boolean = current != true

        fun notifyChanged(context: Context, switch: LabSwitch) {
            context.sendBroadcast(
                Intent(ACTION_CHANGED).setPackage(context.packageName).putExtra(EXTRA_SWITCH, switch.name)
            )
        }
    }
}

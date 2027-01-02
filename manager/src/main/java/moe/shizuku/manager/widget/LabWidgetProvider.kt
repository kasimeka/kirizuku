package moe.shizuku.manager.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.widget.RemoteViews
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.lockdown.Lockdowns
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.SwitchIcon
import moe.shizuku.manager.utils.pendingActivity
import moe.shizuku.manager.utils.pendingBroadcast

/** A [LabSwitch] as a widget. State is read at each draw, never kept; work runs off the main thread via [goAsync]. */
abstract class LabWidgetProvider(internal val switch: LabSwitch) : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        draw(context, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        draw(context, intArrayOf(appWidgetId))
    }

    override fun onReceive(context: Context, intent: Intent) {
        when {
            intent.action != ACTION_TOGGLE -> super.onReceive(context, intent)
            Lockdowns.isOn() -> Toast.makeText(context, R.string.lockdown_title, Toast.LENGTH_SHORT).show()
            else -> toggle(context)
        }
    }

    private fun toggle(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                awaitKnownState()
                val current = switch.isOn()
                // Drawn as off and on by now: the next tap asks.
                val isLate = current == true && switch.offQuestion(context) != null
                val changed = if (isLate) current else switch.toggle(context, current)

                if (changed != null) awaitKnownState()
                // A change that was refused leaves the state as it was, which is what the widget goes on showing.
                val state = showLatest(switch, switch::isOn) { show(context, it) }
                switch.announce(context, state.takeIf { changed != null })
            } finally {
                pending.finish()
            }
        }
    }

    private fun draw(context: Context, ids: IntArray) {
        if (ids.isEmpty()) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                awaitKnownState()
                val _ = showLatest(switch, switch::isOn) { drawNow(context, ids, it) }
            } finally {
                pending.finish()
            }
        }
    }

    /** A fresh process gets the binder a moment after it starts. */
    private fun awaitKnownState() {
        repeat(READ_ATTEMPTS - 1) {
            if (switch.isOn() != null) return
            Thread.sleep(READ_RETRY_MS)
        }
    }

    internal fun show(context: Context, on: Boolean?) = drawNow(context, widgetIds(context), on)

    private fun drawNow(context: Context, ids: IntArray, on: Boolean?) {
        if (ids.isEmpty()) return

        val manager = widgetManager(context) ?: return
        for (id in ids) {
            manager.updateAppWidget(id, views(context, on, compact = isCompact(manager, id)))
        }
    }

    private fun isCompact(manager: AppWidgetManager, id: Int): Boolean =
        isCompact(manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH))

    private fun views(context: Context, on: Boolean?, compact: Boolean): RemoteViews {
        val views =
            RemoteViews(
                context.packageName,
                if (compact) R.layout.widget_lab_switch_compact else R.layout.widget_lab_switch,
            )
        val look = LabSwitch.Look.of(on)

        if (!compact) {
            views.setTextViewText(R.id.widget_title, context.getString(switch.label))
            views.setTextViewText(R.id.widget_state, context.getString(look.label))
        }

        val iconDp = if (compact) 28 else 26
        val size =
            TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    iconDp.toFloat(),
                    context.resources.displayMetrics,
                )
                .toInt()
                .coerceAtLeast(1)
        views.setImageViewBitmap(R.id.widget_icon, SwitchIcon.bitmap(switch.image, size))

        // Only alpha here: a tint set in RemoteViews is frozen across theme changes; the layout's tint is not.
        views.setFloat(R.id.widget_icon, "setAlpha", if (look == ON) 1f else OFF_ICON_ALPHA)

        views.setOnClickPendingIntent(R.id.widget_root, tapIntent(context, on))
        return views
    }

    /** The question opens from the tap itself: a broadcast may not open a screen. */
    private fun tapIntent(context: Context, on: Boolean?): PendingIntent {
        val question = if (on == true) switch.offQuestion(context) else null
        if (question != null) return context.pendingActivity(0, question)
        val intent = Intent(context, this::class.java).setAction(ACTION_TOGGLE)
        return context.pendingBroadcast(0, intent)
    }

    private fun widgetIds(context: Context): IntArray =
        widgetManager(context)?.getAppWidgetIds(ComponentName(context, this::class.java)) ?: IntArray(0)

    /** Null where the device has no app widgets (Wear OS), which the platform type would hide until it crashed. */
    private fun widgetManager(context: Context): AppWidgetManager? = AppWidgetManager.getInstance(context)

    companion object {
        private const val ACTION_TOGGLE = "moe.shizuku.manager.action.LAB_WIDGET_TOGGLE"

        private const val READ_ATTEMPTS = 3
        private const val READ_RETRY_MS = 500L

        private const val OFF_ICON_ALPHA = 0.42f

        /** Between one cell (~70dp) and two (~140dp). */
        private const val COMPACT_WIDTH_DP = 100

        /** 0 means no size reported yet, not a tiny widget. */
        internal fun isCompact(widthDp: Int): Boolean = widthDp in 1 until COMPACT_WIDTH_DP
    }
}

// One class per widget: each is its own manifest component.

class ServiceWidgetProvider : LabWidgetProvider(CoreSwitch.SERVICE)

class HidingWidgetProvider : LabWidgetProvider(CoreSwitch.HIDING)

class DeveloperOptionsWidgetProvider : LabWidgetProvider(CoreSwitch.DEVELOPER_OPTIONS)

class UsbDebuggingWidgetProvider : LabWidgetProvider(CoreSwitch.USB_DEBUGGING)

class WirelessDebuggingWidgetProvider : LabWidgetProvider(CoreSwitch.WIRELESS_DEBUGGING)

class WatchdogWidgetProvider : LabWidgetProvider(CoreSwitch.WATCHDOG)

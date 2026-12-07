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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.SwitchIcon
import moe.shizuku.manager.utils.pendingBroadcast

/** A [LabSwitch] as a widget. State is read at each draw, never kept; work runs off the main thread via [goAsync]. */
abstract class LabWidgetProvider(private val switch: LabSwitch) : AppWidgetProvider() {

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
        when (intent.action) {
            ACTION_TOGGLE -> toggle(context)
            LabSwitch.ACTION_CHANGED ->
                if (intent.getStringExtra(LabSwitch.EXTRA_SWITCH) == switch.name) {
                    draw(context, widgetIds(context))
                } else {
                    super.onReceive(context, intent)
                }

            else -> super.onReceive(context, intent)
        }
    }

    private fun toggle(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val changed = switch.toggle(context, readState())

                val state = if (changed != null) readState() else null
                drawNow(context, widgetIds(context), state)
                switch.announce(context, state)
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
                drawNow(context, ids, readState())
            } finally {
                pending.finish()
            }
        }
    }

    /** A fresh process gets the binder a moment after it starts. */
    private fun readState(): Boolean? {
        repeat(READ_ATTEMPTS) { attempt ->
            switch.isOn()?.let {
                return it
            }
            if (attempt < READ_ATTEMPTS - 1) Thread.sleep(READ_RETRY_MS)
        }
        return null
    }

    private fun drawNow(context: Context, ids: IntArray, on: Boolean?) {
        if (ids.isEmpty()) return

        val manager = AppWidgetManager.getInstance(context)
        for (id in ids) {
            manager.updateAppWidget(id, views(context, on, compact = isCompact(context, id)))
        }
    }

    private fun isCompact(context: Context, id: Int): Boolean {
        val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
        return isCompact(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH))
    }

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
        views.setFloat(R.id.widget_icon, "setAlpha", if (look == LabSwitch.Look.ON) 1f else OFF_ICON_ALPHA)

        views.setOnClickPendingIntent(R.id.widget_root, toggleIntent(context))
        return views
    }

    private fun toggleIntent(context: Context): PendingIntent {
        val intent = Intent(context, this::class.java).setAction(ACTION_TOGGLE)
        return context.pendingBroadcast(0, intent)
    }

    private fun widgetIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, this::class.java))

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

class ServiceWidgetProvider : LabWidgetProvider(LabSwitch.SERVICE)

class FirewallWidgetProvider : LabWidgetProvider(LabSwitch.FIREWALL)

class AutoStartWidgetProvider : LabWidgetProvider(LabSwitch.AUTOSTART)

class HidingWidgetProvider : LabWidgetProvider(LabSwitch.HIDING)

class DeveloperOptionsWidgetProvider : LabWidgetProvider(LabSwitch.DEVELOPER_OPTIONS)

class UsbDebuggingWidgetProvider : LabWidgetProvider(LabSwitch.USB_DEBUGGING)

class WirelessDebuggingWidgetProvider : LabWidgetProvider(LabSwitch.WIRELESS_DEBUGGING)

class HideDeveloperOptionsWidgetProvider : LabWidgetProvider(LabSwitch.HIDE_DEVELOPER_OPTIONS)

class HideUsbWidgetProvider : LabWidgetProvider(LabSwitch.HIDE_USB_DEBUGGING)

class HideWirelessWidgetProvider : LabWidgetProvider(LabSwitch.HIDE_WIRELESS_DEBUGGING)

class HideAccessibilityWidgetProvider : LabWidgetProvider(LabSwitch.HIDE_ACCESSIBILITY)

class HidePrivateDnsWidgetProvider : LabWidgetProvider(LabSwitch.HIDE_PRIVATE_DNS)

class HideVpnWidgetProvider : LabWidgetProvider(LabSwitch.HIDE_VPN)

class ForceDarkWidgetProvider : LabWidgetProvider(LabSwitch.FORCE_DARK)

class WatchdogWidgetProvider : LabWidgetProvider(LabSwitch.WATCHDOG)

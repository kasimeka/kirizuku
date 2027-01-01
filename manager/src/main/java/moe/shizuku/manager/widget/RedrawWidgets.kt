package moe.shizuku.manager.widget

import android.content.Context
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.LabSwitch

internal val WIDGETS =
    listOf(
        ServiceWidgetProvider(),
        HidingWidgetProvider(),
        DeveloperOptionsWidgetProvider(),
        UsbDebuggingWidgetProvider(),
        WirelessDebuggingWidgetProvider(),
        WatchdogWidgetProvider(),
        FirewallWidgetProvider(),
        ForceDarkWidgetProvider(),
        AutoStartWidgetProvider(),
    )

/**
 * Shows [on] on the widgets of [switch], and has when it returns. Not by a broadcast: Android 17 leaves what an app
 * sends to itself until the app's process is awake again. Before the first unlock there are no widgets to ask for, and
 * Android throws at the question; it has them drawn when the user unlocks.
 */
fun redrawWidgets(context: Context, switch: LabSwitch, on: Boolean?) {
    if (!context.isUserUnlockedCompat()) return
    WIDGETS.filter { it.switch == switch }.forEach { it.show(context, on) }
}

/** With the present state. One after another, so that what was read last is drawn last. */
internal fun redrawWidgets(context: Context, switch: CoreSwitch) =
    synchronized(switch) { redrawWidgets(context, switch, switch.isOn()) }

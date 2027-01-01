package moe.shizuku.manager.widget

import android.content.Context
import moe.shizuku.manager.manage.LabSwitch

private val WIDGETS =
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
 * sends to itself until the app's process is awake again.
 */
fun redrawWidgets(context: Context, switch: LabSwitch, on: Boolean?) =
    WIDGETS.filter { it.switch == switch }.forEach { it.show(context, on) }

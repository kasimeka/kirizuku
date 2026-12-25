package moe.shizuku.manager.widget

import moe.shizuku.manager.service.AutoStartExtensionSwitch

/** Home screen widget proxy delegating to the `autostart` Lua extension switch. */
class AutoStartWidgetProvider : LabWidgetProvider(AutoStartExtensionSwitch)

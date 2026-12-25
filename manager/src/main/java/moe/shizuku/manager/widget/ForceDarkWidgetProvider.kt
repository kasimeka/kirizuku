package moe.shizuku.manager.widget

import moe.shizuku.manager.service.ForceDarkExtensionSwitch

/** Home screen widget proxy delegating to the `forcedark` Lua extension switch. */
class ForceDarkWidgetProvider : LabWidgetProvider(ForceDarkExtensionSwitch)

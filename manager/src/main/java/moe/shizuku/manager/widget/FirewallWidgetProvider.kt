package moe.shizuku.manager.widget

import moe.shizuku.manager.service.FirewallExtensionSwitch

/** Home-screen widget proxy delegating to the `firewall` Lua extension switch. */
class FirewallWidgetProvider : LabWidgetProvider(FirewallExtensionSwitch)

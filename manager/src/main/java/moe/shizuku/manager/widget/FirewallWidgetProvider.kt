package moe.shizuku.manager.widget

import moe.shizuku.manager.service.FirewallSwitch

/** Home-screen widget proxy delegating to the `firewall` Lua extension switch. */
class FirewallWidgetProvider : LabWidgetProvider(FirewallSwitch)

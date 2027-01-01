package moe.shizuku.manager.ext.api

import android.content.Context
import android.os.Build
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.FirewallChain
import moe.shizuku.manager.manage.FirewallList
import moe.shizuku.manager.manage.LabsReapply
import moe.shizuku.manager.manage.WifiFirewall
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.manage.gate.FIREWALL_GATE

internal fun firewallApi(app: Context): ApiNamespace =
    apiNamespace("firewall") {
        on("status") {
            record(
                "supported" to
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || FirewallChain.isAvailable()).lua(),
                "mobile_only_supported" to AppFirewall.supportsMobileOnly().lua(),
                "gate_on" to BlockedGates.isEnabled(FIREWALL_GATE).lua(),
                "chain_on" to FirewallChain.isOn()?.lua(),
                "wifi_supported" to WifiFirewall.isSupported().lua(),
                "rules_restored" to LabsReapply.areRulesRestored().lua(),
                "blocked_count" to FirewallList.readFirewallBlockedInstalled().size.lua(),
            )
        }
        on("rules") {
            val blocked = FirewallList.readFirewallBlockedInstalled()
            val mobileOnly = FirewallList.readFirewallMobileOnly()
            val wifi = FirewallList.readWifiBlocked()
            (blocked + mobileOnly + wifi).sortedWith(compareBy({ it.packageName }, { it.user.value })).pageOf(
                args.page(LIST_ROWS_MAX)
            ) { rule ->
                rule.lua(
                    "blocked" to (rule in blocked).lua(),
                    "mobile_only" to (rule in mobileOnly).lua(),
                    "wifi_blocked" to (rule in wifi).lua(),
                )
            }
        }
        on("set_blocked") {
            val target = args.app()
            val blocked = args.flag("blocked")
            requireShizuku()
            changed(
                BlockedGates.settle(FIREWALL_GATE, target, blocked) {
                    AppFirewall.setNetworkBlocked(app, target, blocked)
                },
                "the rule of ${target.packageName} did not change",
            )
        }
        on("set_mobile_only") {
            val target = args.app()
            val mobileOnly = args.flag("mobile_only")
            requireShizuku()
            changed(
                AppFirewall.setFirewallMobileOnly(app, target, mobileOnly),
                "the rule of ${target.packageName} did not change",
            )
        }
        onChecked("set_wifi_blocked", { requireRoot() }) {
            val target = args.app()
            val blocked = args.flag("blocked")
            changed(
                WifiFirewall.setBlocked(app, target, blocked),
                "the rule of ${target.packageName} did not change",
            )
        }
        on("set_chain") {
            val enabled = args.flag("enabled")
            requireShizuku()
            changed(AppFirewall.setInForce(app, enabled), "Android kept the firewall chain as it was")
        }
        on("set_gate") {
            val enabled = args.flag("enabled")
            requireShizuku()
            changed(AppFirewall.setEnabled(app, enabled), "not every app could be changed")
        }
    }

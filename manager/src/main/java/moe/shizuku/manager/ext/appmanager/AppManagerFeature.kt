package moe.shizuku.manager.ext.appmanager

import android.content.Context
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.FirewallList
import moe.shizuku.manager.manage.RotationLock
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.manage.gate.FIREWALL_GATE
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold

/** What stays in force while App manager is closed, until its switch or App manager itself is turned off. */
internal enum class AppManagerFeature(val startsOn: Boolean) {
    FIREWALL(startsOn = true) {
        override fun isOn(): Boolean = BlockedGates.isEnabled(FIREWALL_GATE)

        override fun set(context: Context, on: Boolean) {
            val _ = runCatching {
                BlockedGates.set(FIREWALL_GATE, on, FirewallList::readFirewallBlockedInstalled) { app, block ->
                    AppFirewall.setNetworkBlocked(context, app, block)
                }
            }
        }
    },
    FORCE_DARK(startsOn = false) {
        override fun isOn(): Boolean = ForceDark.isEnabled()

        override fun set(context: Context, on: Boolean) {
            ForceDark.setEnabled(on)
            if (!on) {
                val _ = runCatching { ForceDarkHold.restoreAlways() }
            }
            HidingWatchService.refresh(context)
        }
    },
    ROTATION(startsOn = true) {
        override fun isOn(): Boolean = RotationOverride.isEnabled()

        override fun set(context: Context, on: Boolean) {
            val _ = runCatching { RotationOverride.setEnabled(on) }
            if (!on) {
                val _ = runCatching { RotationLock.restore() }
            }
            HidingWatchService.refresh(context)
        }
    };

    abstract fun isOn(): Boolean

    abstract fun set(context: Context, on: Boolean)
}

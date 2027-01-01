package moe.shizuku.manager.service

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.ext.appmanager.AppManagerFeature
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.FirewallChain
import moe.shizuku.manager.manage.LabSwitch

/** Whether the blocks of App manager's Block network are in force. */
class FirewallTileService : LabTileService(FirewallSwitch)

internal object FirewallSwitch : LabSwitch {
    override val label: Int = R.string.firewall
    override val image = Icons.Outlined.Shield

    override fun isOn(): Boolean? =
        if (AppManager.isOn()) FirewallChain.isOn()?.let { it && AppManagerFeature.FIREWALL.isOn() } else null

    override fun apply(context: Context, on: Boolean): Boolean? {
        if (!AppManager.isOn()) return null
        if (on && !AppManagerFeature.FIREWALL.isOn()) AppManagerFeature.FIREWALL.set(context, true)
        val _ = AppFirewall.setInForce(context, on)
        return isOn()
    }
}

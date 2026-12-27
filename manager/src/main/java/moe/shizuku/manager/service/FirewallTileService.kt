package moe.shizuku.manager.service

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.manage.LabSwitch

/** Quick Settings tile proxy delegating to the `firewall` Lua extension switch. */
class FirewallTileService : LabTileService(FirewallExtensionSwitch)

internal object FirewallExtensionSwitch : LabSwitch {
    override val name: String = "FIREWALL"
    override val label: Int = R.string.firewall
    override val image = Icons.Outlined.Shield

    override fun isOn(): Boolean? = ExtensionHost.switchFor("firewall")?.isOn()

    override fun apply(context: Context, on: Boolean): Boolean? =
        ExtensionHost.switchFor("firewall")?.apply(context, on)
}

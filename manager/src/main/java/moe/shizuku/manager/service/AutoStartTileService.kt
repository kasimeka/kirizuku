package moe.shizuku.manager.service

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.manage.LabSwitch

/** Quick Settings tile proxy delegating to the `autostart` Lua extension switch. */
class AutoStartTileService : LabTileService(AutoStartExtensionSwitch)

internal object AutoStartExtensionSwitch : LabSwitch {
    override val name: String = "AUTOSTART"
    override val label: Int = R.string.tab_autostart
    override val image = Icons.Outlined.RestartAlt

    override fun isOn(): Boolean? = ExtensionHost.switchFor("autostart")?.isOn()

    override fun apply(context: Context, on: Boolean): Boolean? =
        ExtensionHost.switchFor("autostart")?.apply(context, on)
}

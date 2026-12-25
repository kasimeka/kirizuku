package moe.shizuku.manager.service

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DarkMode
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.manage.LabSwitch

/** Quick Settings tile proxy delegating to the `forcedark` Lua extension switch. */
class ForceDarkTileService : LabTileService(ForceDarkExtensionSwitch)

internal object ForceDarkExtensionSwitch : LabSwitch {
    override val name: String = "FORCE_DARK"
    override val label: Int = R.string.tab_force_dark
    override val image = Icons.Outlined.DarkMode

    override fun isOn(): Boolean? = ExtensionHost.switchFor("forcedark")?.isOn()

    override fun apply(context: Context, on: Boolean): Boolean? =
        ExtensionHost.switchFor("forcedark")?.apply(context, on)
}

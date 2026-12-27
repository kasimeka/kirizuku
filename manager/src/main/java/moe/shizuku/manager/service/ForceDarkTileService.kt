package moe.shizuku.manager.service

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DarkMode
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.ext.appmanager.AppManagerFeature
import moe.shizuku.manager.manage.LabSwitch

/** Whether App manager's Force dark mode is in force. */
class ForceDarkTileService : LabTileService(ForceDarkSwitch)

internal object ForceDarkSwitch : LabSwitch {
    override val name: String = "FORCE_DARK"
    override val label: Int = R.string.tab_force_dark
    override val image = Icons.Outlined.DarkMode

    override fun isOn(): Boolean? = if (AppManager.isOn()) AppManagerFeature.FORCE_DARK.isOn() else null

    override fun apply(context: Context, on: Boolean): Boolean? {
        if (!AppManager.isOn()) return null
        AppManagerFeature.FORCE_DARK.set(context, on)
        return isOn()
    }
}

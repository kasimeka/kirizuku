package moe.shizuku.manager.start

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.StartMethod
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.SettingsWrite
import moe.shizuku.manager.manage.NetworkHold

/** The TCP mode rule for the stored start method [method]. */
fun tcpModeRuleFor(method: StartMethod): StartConfigPolicy.Rule =
    StartConfigPolicy.tcpModeRule(StartConfigPolicy.TransportMethod.of(method))

/** Turns TCP mode on, the way the Settings switch does; the screens follow the stored value. */
fun turnOnTcpMode() {
    ShizukuSettings.setTcpMode(true)
    Log.event(SettingsWrite(TCP_MODE_ON))
}

/** Turns TCP mode off, the way the Settings switch does. Closing the port is the caller's. */
fun turnOffTcpMode() {
    ShizukuSettings.setTcpMode(false)
    Log.event(SettingsWrite(TCP_MODE_OFF))
    NetworkHold.endIfStartNeedsWifi(ShizukuApplication.appContext)
}

/** Chooses [method] for every start from now on, and turns on TCP mode when it requires it. */
fun chooseStartMethod(method: StartMethod) {
    ShizukuSettings.setStartMethod(method)
    if (tcpModeRuleFor(method) == REQUIRED && !ShizukuSettings.getTcpMode()) turnOnTcpMode()
    NetworkHold.endIfStartNeedsWifi(ShizukuApplication.appContext)
}

/**
 * A start whose [method] requires TCP mode turns it on when it is off, as if from the Settings switch, and says so: the
 * method was chosen before it required it, or the setting was turned off or imported since.
 */
suspend fun turnOnTcpModeForStart(context: Context, method: StartMethod) {
    if (tcpModeRuleFor(method) != REQUIRED || ShizukuSettings.getTcpMode()) return
    withContext(Dispatchers.Main) {
        turnOnTcpMode()
        Toast.makeText(context, R.string.start_tcp_mode_turned_on, Toast.LENGTH_LONG).show()
    }
}

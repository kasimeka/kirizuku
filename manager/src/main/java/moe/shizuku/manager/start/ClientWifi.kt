package moe.shizuku.manager.start

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ClientWifiEvent
import moe.shizuku.manager.log.ClientWifiWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.WifiEvent
import moe.shizuku.manager.shell.ShellSession
import moe.shizuku.manager.utils.ShizukuStateMachine

/**
 * Single-radio devices (FYT 7870, Android 13) drop the Wi-Fi client for a hotspot, and adbd's wireless server needs
 * that Wi-Fi ("Not enabling adbwifi."). There Loopback waits for Wi-Fi instead, and [AdbPortPersistence] covers no
 * network.
 */
object ClientWifi {

    private const val POLL_MS = 500L

    private const val RESTORE_GRACE_MS = 15_000L

    /** `Settings.Global.WIFI_ON`. */
    private const val WIFI_ON = "wifi_on"

    private const val WIFI_DISABLED = 0
    private const val WIFI_DISABLED_AIRPLANE_ON = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun wifi(context: Context): WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    fun isEnabled(context: Context): Boolean? = runCatching { wifi(context)?.isWifiEnabled }.getOrNull()

    /** Unlike [isEnabled], true while the radio is still coming up or held by a hotspot. */
    fun wantsWifi(context: Context): Boolean? {
        val radio =
            runCatching {
                    wifi(context)?.wifiState?.let {
                        it == WifiManager.WIFI_STATE_ENABLED || it == WifiManager.WIFI_STATE_ENABLING
                    }
                }
                .getOrNull()
        val toggle =
            runCatching {
                    Settings.Global.getInt(context.applicationContext.contentResolver, WIFI_ON, -1).takeIf { it >= 0 }
                }
                .getOrNull()
        return wifiWanted(radio, toggle)
    }

    /** Connectivity, not Wi-Fi: no location permission, and a hotspot is not in its list. */
    @Suppress("DEPRECATION")
    fun isConnected(context: Context): Boolean =
        runCatching {
                val cm =
                    context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.allNetworks.any { network ->
                    cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                }
            }
            .getOrDefault(false)

    /** What this build was seen to do wins over what the platform claims. */
    fun hotspotDisplacesClient(context: Context): Boolean? {
        if (ShizukuSettings.getHotspotDisplacesWifiBuild() == Build.FINGERPRINT) return true
        return staApConcurrency(context)?.not()
    }

    private fun staApConcurrency(context: Context): Boolean? =
        runCatching { wifi(context)?.isStaApConcurrencySupported }.getOrNull()

    fun rememberDisplacement() {
        ShizukuSettings.setHotspotDisplacesWifiBuild(Build.FINGERPRINT)
    }

    /** Waits for the platform's own "start client mode" first, then tries the API, then the shell. */
    fun restoreAfterHotspot(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            val end = SystemClock.elapsedRealtime() + RESTORE_GRACE_MS
            while (SystemClock.elapsedRealtime() < end) {
                if (isEnabled(appContext) != false) {
                    Log.event(ClientWifiEvent(ON_AFTER_HOTSPOT))
                    return@launch
                }
                delay(POLL_MS)
            }

            // The user may have turned Wi-Fi off meanwhile.
            val toggle =
                runCatching {
                        Settings.Global.getInt(appContext.contentResolver, WIFI_ON, -1)
                    }
                    .getOrDefault(-1)
            if (toggle == WIFI_DISABLED || toggle == WIFI_DISABLED_AIRPLANE_ON) {
                Log.event(ClientWifiEvent(LEFT_OFF))
                return@launch
            }

            @Suppress("DEPRECATION")
            val viaApi = runCatching { wifi(appContext)?.setWifiEnabled(true) == true }.getOrDefault(false)
            if (viaApi && isEnabled(appContext) != false) {
                Log.event(ClientWifiEvent(ON_THROUGH_SERVICE))
                return@launch
            }
            val what =
                when (enableThroughShell()) {
                    true -> ClientWifiWhat.ON_THROUGH_SHELL
                    false -> ClientWifiWhat.SHELL_FAILED
                    null -> ClientWifiWhat.NO_SHELL
                }
            Log.event(ClientWifiEvent(what))
        }
    }

    /** Null when there was no shell to ask. */
    private fun enableThroughShell(): Boolean? {
        if (!ShizukuStateMachine.isRunning()) return null
        val code =
            runCatching { ShellSession().run("cmd wifi set-wifi-enabled enabled") {} }
                .onFailure { Log.event(WifiEvent(COMMAND_DID_NOT_RUN, error = ErrorClass.of(it))) }
                .getOrNull() ?: return null
        if (code != 0) Log.event(WifiEvent(COMMAND_FAILED, exitCode = code))
        return code == 0
    }
}

/** [wifiOnSetting]: 1 on, 2 on in airplane mode, 0 and 3 off. Either saying on is enough: each can lag the other. */
internal fun wifiWanted(radioOnOrComingOn: Boolean?, wifiOnSetting: Int?): Boolean? =
    when {
        radioOnOrComingOn == true -> true
        wifiOnSetting == 1 || wifiOnSetting == 2 -> true
        radioOnOrComingOn == false || wifiOnSetting != null -> false
        else -> null
    }

/** Unknown counts as no. */
internal fun shouldAvoidHotspot(wantsWifi: Boolean?, hotspotDisplacesClient: Boolean?): Boolean =
    wantsWifi == true && hotspotDisplacesClient == true

/** On before (not merely coming up) and off now; unknown is no, so a guess never marks a device. */
internal fun displacementObserved(wifiEnabledBefore: Boolean?, wifiEnabledNow: Boolean?): Boolean =
    wifiEnabledBefore == true && wifiEnabledNow == false

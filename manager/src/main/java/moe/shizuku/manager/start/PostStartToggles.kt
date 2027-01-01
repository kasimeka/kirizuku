package moe.shizuku.manager.start

import android.content.Context
import android.provider.Settings
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.StartMethod
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.log.StateMachineWhat

/** Stored tri-state of "ADB without Developer options", making the unset first-start state explicit. */
enum class DeveloperOptionsPreference {
    UNSET,
    ENABLED,
    DISABLED,
}

/** Pure inputs for deciding which debugging switches to turn off once a start has settled. */
data class PostStartInput(
    val config: StartConfigPolicy.Config,
    val environment: AdbEnvironment,
    val userUnlocked: Boolean,
    val developerOptionsPreference: DeveloperOptionsPreference,
    val hideDeveloperOptionsAfterStart: Boolean,
)

/** What the shell should apply once the ADB connection has closed and the server has settled. */
data class PostStartPlan(
    val autoEnableDeveloperOptionsHiding: Boolean,
    val hideDeveloperOptions: Boolean,
    val usbAction: StartConfigPolicy.UsbAfterStart,
    val disableWireless: Boolean,
)

/**
 * Decides which debugging switches to turn off once a start has settled.
 *
 * "ADB without Developer options" is on by default once a first start settles ([DeveloperOptionsPreference.UNSET]),
 * unless the user has explicitly disabled it ([DeveloperOptionsPreference.DISABLED]) or root started the server.
 */
fun planPostStartToggles(input: PostStartInput): PostStartPlan {
    val norm = StartConfigPolicy.normalize(input.config)
    // A start with Root touches no debugging, so by itself it has nothing to hide.
    val hidesUnlessRefused = norm.method != ROOT
    val autoEnableDeveloper = hidesUnlessRefused && input.developerOptionsPreference == DeveloperOptionsPreference.UNSET
    val effectiveDeveloperEnabled =
        when (input.developerOptionsPreference) {
            DeveloperOptionsPreference.ENABLED -> true
            DeveloperOptionsPreference.UNSET -> hidesUnlessRefused
            DeveloperOptionsPreference.DISABLED -> false
        }
    val usbAction = StartConfigPolicy.usbAfterStart(norm, input.environment, input.userUnlocked)
    val wirelessOff = AdbEnvironment.Event.WirelessDebugging(on = false)
    val afterUsb =
        if (usbAction == TURN_OFF) input.environment.after(AdbEnvironment.Event.UsbDebugging(on = false))
        else input.environment
    return PostStartPlan(
        autoEnableDeveloperOptionsHiding = autoEnableDeveloper,
        hideDeveloperOptions = effectiveDeveloperEnabled && input.hideDeveloperOptionsAfterStart,
        usbAction = usbAction,
        // By what runs, as a start can go another way than the method in Settings.
        disableWireless =
            norm.autoDisableWireless &&
                norm.autoDisableWirelessAfterStart &&
                ShizukuStops !in afterUsb.lossesFrom(wirelessOff),
    )
}

/**
 * Applies post-start debugging toggle changes once the ADB socket is closed and the server has settled.
 *
 * Blocking (may fall back to the server shell): call off the main thread.
 */
@Suppress("TooGenericExceptionCaught") // Server binder and package-manager calls can rethrow runtime exceptions.
fun applyPostStartToggles(context: Context) {
    val appContext = context.applicationContext
    try {
        val environment = appContext.askedAdbEnvironment()
        val method = if (environment.server == ADB) ShizukuSettings.getStartMethod() else StartMethod.ROOT
        val plan =
            planPostStartToggles(
                PostStartInput(
                    config =
                        StartConfigPolicy.Config(
                            method = StartConfigPolicy.TransportMethod.of(method),
                            tcpMode = ShizukuSettings.getTcpMode(),
                            autoDisableUsb = ShizukuSettings.getAutoDisableUsbDebugging(),
                            autoDisableUsbAfterStart = ShizukuSettings.getAutoDisableUsbDebuggingAfterStart(method),
                            autoDisableWireless = ShizukuSettings.getAutoDisableWirelessDebugging(),
                            autoDisableWirelessAfterStart = ShizukuSettings.getAutoDisableWirelessDebuggingAfterStart(),
                        ),
                    environment = environment,
                    userUnlocked = appContext.isUserUnlockedCompat(),
                    developerOptionsPreference = ShizukuSettings.getDeveloperOptionsHidingPreference(),
                    hideDeveloperOptionsAfterStart = ShizukuSettings.getAdbWithoutDeveloperOptionsAfterStart(),
                )
            )

        if (plan.autoEnableDeveloperOptionsHiding) {
            ShizukuSettings.setAdbWithoutDeveloperOptions(appContext, true)
        }

        when (plan.usbAction) {
            StartConfigPolicy.UsbAfterStart.KEEP_ONLY_SWITCH ->
                Log.event(StateMachineEvent(StateMachineWhat.USB_LEFT_ON_ONLY_SWITCH))
            StartConfigPolicy.UsbAfterStart.KEEP_UNTIL_UNLOCK ->
                Log.event(StateMachineEvent(StateMachineWhat.USB_LEFT_ON_UNTIL_UNLOCK))
            StartConfigPolicy.UsbAfterStart.LEAVE,
            StartConfigPolicy.UsbAfterStart.TURN_OFF -> Unit
        }

        val disableUsb = plan.usbAction == StartConfigPolicy.UsbAfterStart.TURN_OFF
        if (!plan.hideDeveloperOptions && !disableUsb && !plan.disableWireless) return

        // Developer options first: keeps active transports on for the two below to judge.
        if (plan.hideDeveloperOptions && !applyAdbWithoutDeveloperOptions(appContext, environment)) {
            Log.event(StateMachineEvent(StateMachineWhat.DEVELOPER_OPTIONS_HIDE_FAILED))
        }
        if (disableUsb && !appContext.writeGlobalSetting(Settings.Global.ADB_ENABLED, 0)) {
            Log.event(StateMachineEvent(StateMachineWhat.USB_OFF_FAILED))
        }
        if (plan.disableWireless && !appContext.writeGlobalSetting("adb_wifi_enabled", 0)) {
            Log.event(StateMachineEvent(StateMachineWhat.WIRELESS_OFF_FAILED))
        }
    } catch (e: Exception) {
        Log.event(StateMachineEvent(StateMachineWhat.TOGGLES_OFF_FAILED, error = ErrorClass.of(e)))
    }
}

package moe.shizuku.manager.manage

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.start.stopShizuku
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku

/**
 * Whole-feature switches for tiles and widgets, delegating to the owners so they act exactly like the in-app ones.
 * States are read from their owners, except a write to an Android 17 redacted setting, kept for this process.
 */
enum class LabSwitch(
    @param:StringRes val label: Int,
    val image: ImageVector,
    private val settingKey: String? = null,
) {

    SERVICE(R.string.lab_switch_service, Icons.Outlined.PowerSettingsNew),
    FIREWALL(R.string.firewall, Icons.Outlined.Shield),
    AUTOSTART(R.string.tab_autostart, Icons.Outlined.RestartAlt),

    // The platform switches themselves, not hiding them.
    DEVELOPER_OPTIONS(
        R.string.developer_options,
        Icons.Outlined.BugReport,
        "development_settings_enabled",
    ),
    USB_DEBUGGING(R.string.usb_debugging, Icons.Outlined.Cable, "adb_enabled"),
    WIRELESS_DEBUGGING(
        R.string.wireless_debugging,
        Icons.Outlined.Wifi,
        "adb_wifi_enabled",
    ),
    HIDING(R.string.hiding, Icons.Outlined.VisibilityOff),
    HIDE_DEVELOPER_OPTIONS(
        R.string.hide_developer_options,
        Icons.Outlined.DeveloperMode,
    ),
    HIDE_USB_DEBUGGING(R.string.hide_usb_debugging, Icons.Outlined.Usb),
    HIDE_WIRELESS_DEBUGGING(
        R.string.hide_wireless_debugging,
        Icons.Outlined.WifiOff,
    ),
    HIDE_ACCESSIBILITY(R.string.accessibility_services, Icons.Outlined.AccessibilityNew),
    HIDE_PRIVATE_DNS(R.string.hiding_signal_private_dns, Icons.Outlined.Dns),
    HIDE_VPN(R.string.hiding_signal_vpn, Icons.Outlined.VpnKey),
    FORCE_DARK(R.string.tab_force_dark, Icons.Outlined.DarkMode),
    WATCHDOG(R.string.watchdog, Icons.Outlined.MonitorHeart);

    /** Android 17 will not read redacted settings back, and the shell needs a running server. */
    @Volatile private var redactedWrite: Boolean? = null

    private val signal: Signal?
        get() =
            when (this) {
                HIDE_DEVELOPER_OPTIONS -> Signal.DEVELOPER_OPTIONS
                HIDE_USB_DEBUGGING -> Signal.USB_DEBUGGING
                HIDE_WIRELESS_DEBUGGING -> Signal.WIRELESS_DEBUGGING
                HIDE_ACCESSIBILITY -> Signal.ACCESSIBILITY
                HIDE_PRIVATE_DNS -> Signal.PRIVATE_DNS
                HIDE_VPN -> Signal.VPN
                else -> null
            }

    /** Null when nothing could be asked. A change under way reads as the state it is heading for. */
    fun isOn(): Boolean? =
        when (this) {
            // The binder first: a fresh process has not heard about the server yet.
            SERVICE -> Shizuku.pingBinder() || ShizukuStateMachine.get() == ShizukuStateMachine.State.STARTING

            FIREWALL -> FirewallChain.isOn()

            AUTOSTART -> AutoStartGate.isOn()

            HIDING -> Signal.entries.any { HidingLists.isSignalEnabled(it) }

            FORCE_DARK -> ForceDark.isEnabled()

            WATCHDOG -> ShizukuSettings.getWatchdog()

            DEVELOPER_OPTIONS -> readPlatformSwitch(EnvironmentUtils.isDeveloperOptionsSwitchOn())
            USB_DEBUGGING -> readPlatformSwitch(EnvironmentUtils.isAdbEnabled())
            WIRELESS_DEBUGGING -> readPlatformSwitch(EnvironmentUtils.isWirelessDebuggingEnabled())

            else -> signal?.let { HidingLists.isSignalEnabled(it) } ?: settingKey?.let { readGlobal(it) }
        }

    /** The state to show afterwards, or null. Off the main thread: some run shell commands or a whole start. */
    fun apply(context: Context, on: Boolean): Boolean? =
        when (this) {
            SERVICE ->
                if (on) {
                    ShizukuReceiverStarter.start(context, userInitiated = true, reason = "switch")
                    true
                } else if (stopShizuku(context)) {
                    false
                } else {
                    isOn()
                }

            FIREWALL -> if (FirewallChain.setOn(on)) on else FirewallChain.isOn()

            AUTOSTART -> if (AutoStartGate.setOn(on)) on else isOn()

            HIDING -> {
                Signal.entries.forEach { HidingLists.setSignalEnabled(it, on) }
                HidingWatchService.refresh(context)
                on
            }

            FORCE_DARK -> {
                ForceDark.setEnabled(on)
                HidingWatchService.refresh(context)
                on
            }

            WATCHDOG -> {
                ShizukuSettings.setWatchdog(context, on)
                on
            }

            else -> {
                val hiding = signal
                if (hiding != null) applyHiding(context, hiding, on)
                else settingKey?.let { applySetting(context, it, on) }
            }
        }

    private fun applyHiding(context: Context, hiding: Signal, on: Boolean): Boolean {
        HidingLists.setSignalEnabled(hiding, on)
        HidingWatchService.refresh(context)
        return on
    }

    private fun applySetting(context: Context, key: String, on: Boolean): Boolean? {
        val result = writeGlobal(context, key, on)
        if (EnvironmentUtils.isDebugSwitchReadRedacted(key)) {
            redactedWrite = result
        }
        return result
    }

    /** On Android 17 [read] is a redacted 0: ask the shell, then this process's last write, else unknown. */
    private fun readPlatformSwitch(read: Boolean): Boolean? {
        val key = settingKey
        return if (key != null && EnvironmentUtils.isDebugSwitchReadRedacted(key)) {
            readFromShell(key) ?: redactedWrite
        } else {
            read
        }
    }

    private fun readFromShell(key: String): Boolean? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val value = runCatching { runShellCommand("settings get global $key") }.getOrNull()?.trim()
        return when (value) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }

    private fun readGlobal(key: String): Boolean? =
        runCatching {
                Settings.Global.getInt(ShizukuApplication.application.contentResolver, key, 0) != 0
            }
            .getOrNull()

    /**
     * Directly with WRITE_SECURE_SETTINGS (so it works with the server stopped), else through the shell. On Android 17
     * an unthrown direct write is the answer, and the uncheckable shell fallback is not used.
     */
    private fun writeGlobal(context: Context, key: String, on: Boolean): Boolean? {
        val value = if (on) 1 else 0
        val direct =
            runCatching {
                    Settings.Global.putInt(context.contentResolver, key, value)
                }
                .isSuccess

        return when {
            EnvironmentUtils.isDebugSwitchReadRedacted(key) -> if (direct) on else null
            readGlobal(key) == on -> on
            Looper.myLooper() == Looper.getMainLooper() -> {
                Diag.warn(
                    AppConstants.TAG,
                    "Could not write the $key setting, and the shell fallback cannot run on the main thread",
                )
                null
            }
            else -> {
                runShellCommand("settings put global $key $value")
                if (readGlobal(key) == on) on else null
            }
        }
    }

    fun toggle(context: Context, current: Boolean?): Boolean? = apply(context, tapTurnsOn(current))

    /** A toast, since the shade may close under the tap. Null says it could not be moved. */
    fun announce(context: Context, on: Boolean?) {
        val text =
            context.getString(
                when (on) {
                    true -> R.string.lab_switch_is_on
                    false -> R.string.lab_switch_is_off
                    null -> R.string.lab_switch_could_not_change
                },
                context.getString(label),
            )

        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
        }
    }

    /** Shared by tile and widget so they cannot contradict each other. */
    enum class Look(@param:StringRes val label: Int) {
        ON(R.string.on),
        OFF(R.string.off),
        UNKNOWN(R.string.lab_state_unavailable);

        companion object {
            fun of(on: Boolean?): Look =
                when (on) {
                    true -> ON
                    false -> OFF
                    null -> UNKNOWN
                }
        }
    }

    companion object {
        const val ACTION_CHANGED = "moe.shizuku.manager.action.LAB_SWITCH_CHANGED"

        /** [LabSwitch.name]. */
        const val EXTRA_SWITCH = "moe.shizuku.manager.extra.LAB_SWITCH"

        /** Unknown counts as off: a redacted setting is unreadable with the server stopped, but still writable. */
        internal fun tapTurnsOn(current: Boolean?): Boolean = current != true

        fun platformSettingChanges(context: Context): Flow<Unit> =
            callbackFlow {
                    val observer =
                        object : ContentObserver(null) {
                            override fun onChange(selfChange: Boolean) {
                                trySend(Unit)
                            }
                        }
                    val resolver = context.contentResolver
                    entries
                        .mapNotNull { it.settingKey }
                        .forEach {
                            resolver.registerContentObserver(Settings.Global.getUriFor(it), false, observer)
                        }
                    awaitClose { resolver.unregisterContentObserver(observer) }
                }
                .conflate()

        fun notifyChanged(context: Context, switch: LabSwitch) {
            context.sendBroadcast(
                android.content
                    .Intent(ACTION_CHANGED)
                    .setPackage(context.packageName)
                    .putExtra(EXTRA_SWITCH, switch.name)
            )
        }
    }
}

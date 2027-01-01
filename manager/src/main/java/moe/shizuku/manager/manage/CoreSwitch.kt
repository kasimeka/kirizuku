package moe.shizuku.manager.manage

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.start.StartStatus
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.isUnderWay
import moe.shizuku.manager.start.writeGlobalSetting
import moe.shizuku.manager.stop.StopActivity
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.stop.stopShizuku
import moe.shizuku.manager.utils.DebugSwitchState
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand
import rikka.shizuku.Shizuku

/**
 * The switches that are the app's own rather than a Toolbox slice's. States are read from their owners, except a write
 * to an Android 17 redacted setting, kept for this process.
 */
enum class CoreSwitch(
    @param:StringRes override val label: Int,
    override val image: ImageVector,
    private val settingKey: String? = null,
) : LabSwitch {

    SERVICE(R.string.lab_switch_service, Icons.Outlined.PowerSettingsNew),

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
    WATCHDOG(R.string.watchdog, Icons.Outlined.MonitorHeart);

    /** Android 17 will not read redacted settings back, and the shell needs a running server. */
    private val redactedWrite = OwnWrite()

    override fun isOn(): Boolean? =
        when (this) {
            // The binder too: a fresh process has not heard about the server yet.
            SERVICE -> isServiceOn(ShizukuStateMachine.get(), Shizuku.pingBinder(), StartStatusReporter.status.value)

            HIDING -> HidingLists.isActive()

            WATCHDOG -> ShizukuSettings.getWatchdog()

            DEVELOPER_OPTIONS -> readPlatformSwitch(EnvironmentUtils.developerOptionsState())
            USB_DEBUGGING -> readPlatformSwitch(EnvironmentUtils.usbDebuggingState())
            WIRELESS_DEBUGGING -> readPlatformSwitch(EnvironmentUtils.wirelessDebuggingState())
        }

    override fun offQuestion(context: Context): Intent? = if (this == SERVICE) StopActivity.intent(context) else null

    override fun apply(context: Context, on: Boolean): Boolean? =
        when (this) {
            SERVICE ->
                if (on) {
                    ShizukuReceiverStarter.start(context, userInitiated = true, trigger = SWITCH)
                    true
                } else {
                    when (stopShizuku(context, StopMark.STOP, byUser = true)) {
                        Stopping -> false
                        Overtaken -> true
                        is HidingStuck -> null
                    }
                }

            // Pauses rather than empties: the lists say which apps object, and that has not changed.
            HIDING -> {
                HidingLists.setPaused(!on)
                HidingWatchService.refresh(context)
                HidingLists.isActive()
            }

            WATCHDOG -> {
                ShizukuSettings.setWatchdog(context, on)
                on
            }

            DEVELOPER_OPTIONS,
            USB_DEBUGGING,
            WIRELESS_DEBUGGING -> settingKey?.let { applySetting(context, it, on) }
        }

    private fun applySetting(context: Context, key: String, on: Boolean): Boolean? {
        val result = on.takeIf { context.writeGlobalSetting(key, if (on) 1 else 0) }
        if (EnvironmentUtils.isDebugSwitchReadRedacted(key)) {
            redactedWrite.wrote(result, SystemClock.elapsedRealtime())
        }
        return result
    }

    /** On Android 17 [read] is a redacted 0: ask the shell, then this process's last write, else unknown. */
    private fun readPlatformSwitch(read: DebugSwitchState): Boolean? {
        val key = settingKey
        return if (key != null && EnvironmentUtils.isDebugSwitchReadRedacted(key)) {
            readFromShell(key) ?: redactedWrite.isOn
        } else {
            read.isOnIfKnown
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

    companion object {
        fun platformSettingChanges(context: Context): Flow<Unit> =
            callbackFlow {
                    val observer =
                        object : ContentObserver(null) {
                            override fun onChange(selfChange: Boolean, uri: Uri?) {
                                val changed = entries.find { it.settingKey == uri?.lastPathSegment }
                                changed?.redactedWrite?.settingChanged(SystemClock.elapsedRealtime())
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
    }
}

/**
 * A start has no state of its own until it knows a port, which can take minutes: [start] tells of it from the tap on.
 */
internal fun isServiceOn(state: ShizukuStateMachine.State, isAnswering: Boolean, start: StartStatus): Boolean =
    start.isUnderWay ||
        when (state) {
            STARTING -> true
            CALLED_OFF,
            STOPPING,
            EXITING -> false
            RUNNING,
            PORT_CLOSING,
            STOPPED,
            CRASHED -> isAnswering
        }

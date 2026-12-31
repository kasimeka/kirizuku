package moe.shizuku.manager.manage

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Looper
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
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.SettingsWrite
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.stop.StopActivity
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.stop.stopShizuku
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
    @Volatile private var redactedWrite: Boolean? = null

    override fun isOn(): Boolean? =
        when (this) {
            // The binder too: a fresh process has not heard about the server yet.
            SERVICE ->
                ShizukuStateMachine.get() == STARTING || (Shizuku.pingBinder() && !ShizukuStateMachine.isStopping())

            HIDING -> HidingLists.isActive()

            WATCHDOG -> ShizukuSettings.getWatchdog()

            DEVELOPER_OPTIONS -> readPlatformSwitch(EnvironmentUtils.isDeveloperOptionsSwitchOn())
            USB_DEBUGGING -> readPlatformSwitch(EnvironmentUtils.isAdbEnabled())
            WIRELESS_DEBUGGING -> readPlatformSwitch(EnvironmentUtils.isWirelessDebuggingEnabled())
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
                Log.event(SettingsWrite(MAIN_THREAD, key))
                null
            }
            else -> {
                runShellCommand("settings put global $key $value")
                if (readGlobal(key) == on) on else null
            }
        }
    }

    companion object {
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
    }
}

package moe.shizuku.manager.manage

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
        val set = { context.writeGlobalSetting(key, if (on) 1 else 0) }
        val isTaken =
            if (EnvironmentUtils.isDebugSwitchReadRedacted(key)) {
                redactedWrite.write(on, SystemClock.elapsedRealtime(), set)
            } else {
                set()
            }
        return on.takeIf { isTaken }
    }

    private fun readPlatformSwitch(read: DebugSwitchState): Boolean? {
        val key = settingKey ?: return read.isOnIfKnown
        return platformSwitchIsOn(
            read,
            isHidden = EnvironmentUtils.isDebugSwitchReadRedacted(key),
            askServer = { readFromShell(key) },
            ownWrite = redactedWrite.isOn,
        )
    }

    private fun readFromShell(key: String): Boolean? =
        when (readAsServer(key)) {
            "1" -> true
            "0" -> false
            else -> null
        }

    companion object {
        private val platformChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = DROP_OLDEST)

        private val isListening = AtomicBoolean(false)

        /** One observer for the whole process: two would each tell [OwnWrite] of the same change. */
        fun platformSettingChanges(context: Context): Flow<Unit> {
            if (isListening.compareAndSet(false, true)) {
                val observer =
                    object : ContentObserver(null) {
                        override fun onChange(selfChange: Boolean, uri: Uri?) {
                            val changed = entries.find { it.settingKey == uri?.lastPathSegment }
                            changed?.redactedWrite?.settingChanged(SystemClock.elapsedRealtime())
                            val _ = platformChanges.tryEmit(Unit)
                        }
                    }
                val resolver = context.applicationContext.contentResolver
                entries
                    .mapNotNull { it.settingKey }
                    .forEach { resolver.registerContentObserver(Settings.Global.getUriFor(it), false, observer) }
            }
            return platformChanges
        }
    }
}

/**
 * Android 17 shows a hidden setting as 0, so a 1 is always true. Otherwise the server is asked, then what this process
 * wrote last; null where nobody can tell.
 */
internal fun platformSwitchIsOn(
    read: DebugSwitchState,
    isHidden: Boolean,
    askServer: () -> Boolean?,
    ownWrite: Boolean?,
): Boolean? =
    when {
        read == ON -> true
        isHidden -> askServer() ?: ownWrite
        else -> read.isOnIfKnown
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
            EXITING,
            SENT_AWAY -> false
            RUNNING,
            PORT_CLOSING,
            STOPPED,
            CRASHED -> isAnswering
        }

package moe.shizuku.manager.start

import android.content.Context
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbPairingRequiredException
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.ext.server.ServerEvents
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.StartMethod
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.service.LockedBootStartService
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.LEAVING_GRACE_MS
import moe.shizuku.manager.utils.ServerInput
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.worker.AdbStartWorker
import rikka.shizuku.ShizukuManager

/**
 * The one-tap repair behind the "no ADB port" card: open the port and then start over it, so the user doesn't have to
 * go and run a command on a computer.
 *
 * The port can only be created over a live connection and the only one the app can raise by itself is the wireless one,
 * which needs Wi-Fi so when there is no network this reports back with the Wi-Fi kind, which turns the card's action
 * into "Connect" and leaves the user one tap from the actual fix.
 */
/**
 * Stops the server the way the app's own stop button does.
 *
 * The stop is marked as deliberate before the server goes, because the watchdog's whole job is to bring a server back
 * and an intentional stop is the one case where it must not. Whatever was queued to start it is dropped for the same
 * reason: a start sitting in WorkManager would undo this a moment later.
 *
 * Here rather than only in the broadcast receiver that used to hold it, so a tile or a widget can stop the service by
 * the same rules instead of a second copy of them.
 *
 * Returns at once: the server goes when the extensions that clean up after it are done, or after [EXTENSIONS_MS_MAX].
 */
fun stopShizuku(context: Context, byUser: Boolean) {
    ShizukuSettings.setManuallyStopped(true)
    WorkManager.getInstance(context).cancelUniqueWork(AdbStartWorker.UNIQUE_WORK_NAME)
    // And the start the foreground service began before the unlock, if it is still going.
    LockedBootStartService.cancelRun(STOPPED_BY_USER) {}

    clearStartingStatus()

    // Asked again while it is stopping, it changes nothing: one exit is under way.
    if (ShizukuStateMachine.get() != RUNNING) return

    ShizukuStateMachine.tell(ServerInput.StopAsked(byUser))
    stopScope.launch {
        val _ = withTimeoutOrNull(EXTENSIONS_MS_MAX) { ServerEvents.awaitHeard() }
        // Not when a start was asked for meanwhile.
        if (ShizukuStateMachine.get() != STOPPING) return@launch
        ShizukuStateMachine.tell(ExitSent)
        val _ = runCatching { ShizukuManager.exit() }
        // For a server that did not go, which nothing else reports.
        delay(LEAVING_GRACE_MS)
        ShizukuStateMachine.update()
    }
}

/** For all extensions together. */
private const val EXTENSIONS_MS_MAX = 3_000L

private val stopScope = guardedScope()

/**
 * Ends the progress a start put on the screen.
 *
 * Every route that calls a start off needs this: no worker is left to report an end, and while the screen still shows a
 * start in flight, Start stays unusable.
 */
fun clearStartingStatus() {
    if (StartStatusReporter.status.value is Starting) {
        StartStatusReporter.clear()
    }
}

suspend fun openAdbPortAndStart(context: Context) {
    StartStatusReporter.starting()

    val record = Start(USB, OPEN_TCP_PORT)
    val result = runCatching {
        Log.work(record) {
            AdbStarter.openTcpPort(context, ShizukuSettings.getTcpPort(), record).also { opened ->
                if (!opened) record.outcome = FAILED
            }
        }
    }

    if (result.getOrDefault(false)) {
        ShizukuReceiverStarter.start(
            context,
            userInitiated = true,
            startMethod = ShizukuSettings.StartMethod.USB,
            trigger = START_ACTIONS,
        )
        return
    }

    val message = context.usbStartNoPortMessage()
    when {
        result.exceptionOrNull() is AdbPairingRequiredException ->
            StartStatusReporter.failed(
                context.getString(R.string.start_failed_pairing_required),
                PAIRING,
            )

        // Nothing to borrow: connecting is the fix, so offer that.
        !EnvironmentUtils.isWifiConnected() -> StartStatusReporter.failed(message, WIFI)

        // Wi-Fi is there and it still didn't work offer the same fix again.
        else -> StartStatusReporter.failed(message, PORT)
    }
}

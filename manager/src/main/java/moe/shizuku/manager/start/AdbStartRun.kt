package moe.shizuku.manager.start

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbEndpoint
import moe.shizuku.manager.adb.AdbEndpointRefusedException
import moe.shizuku.manager.adb.AdbKeyException
import moe.shizuku.manager.adb.AdbPairingRequiredException
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.adb.HotspotRefusal
import moe.shizuku.manager.adb.Port
import moe.shizuku.manager.adb.StartProgress
import moe.shizuku.manager.adb.WirelessEnabling
import moe.shizuku.manager.adb.WirelessPortHunt
import moe.shizuku.manager.adb.isWirelessDebugging
import moe.shizuku.manager.log.AdbPortEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Hotspot
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PortVerdict
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.StartFailure
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.service.WatchdogGuard
import moe.shizuku.manager.settings.BugReportDialogActivity
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.mayRunNow
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.LEAVING_GRACE_MS
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.STARTING_GRACE_MS
import moe.shizuku.manager.utils.ServerInput
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.awaitLeft
import moe.shizuku.manager.utils.awaitServer
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import rikka.shizuku.Shizuku

/**
 * One attempt to start the server, over ADB or with root, shared by the start worker and the locked-boot foreground
 * service; the [Host] is what differs between them. Retrying is the host's job.
 */
@Suppress("LongParameterList") // What the start record says about the attempt, each named at the call site.
class AdbStartRun(
    context: Context,
    private val host: Host,
    private val requestedMethod: ShizukuSettings.StartMethod,
    trigger: StartTrigger,
    /** The request this attempt answers, which its record is filed under. */
    private val request: RecordId? = null,
    /** Begun before the first unlock: gives up at the first refusal and logs instead of notifying. */
    private val lockedStart: Boolean = false,
    attempt: Int? = null,
    /** The host will not retry a failure of this attempt. */
    private val lastAttempt: Boolean = false,
    private val byUser: Boolean = false,
) {
    private val record = Start(startMethodOf(requestedMethod), trigger, beforeUnlock = lockedStart, attempt = attempt)

    interface Host {
        fun notify(state: WorkerState)

        /** Returns once in the foreground; the hotspot request is gated on it. */
        suspend fun promoteToForeground()

        fun promoteToForegroundAsync()

        fun stoppedState(): WorkerState

        suspend fun checkCancelled() {
            currentCoroutineContext().ensureActive()
        }
    }

    enum class Outcome {
        SUCCESS,
        RETRY,
        FAILURE,
    }

    private val applicationContext: Context = context.applicationContext

    /** The server this start is to take the place of, if any, is no reason to end it. */
    private val serverRanBefore = ShizukuStateMachine.get() == RUNNING

    private fun notify(state: WorkerState) = host.notify(state)

    /** [reserved]: the caller already called [reserveAttempt]. The reservation is released here either way. */
    suspend fun execute(reserved: Boolean = false): Outcome {
        if (!reserved) reserveAttempt()
        return Log.work(record, request) {
            try {
                when {
                    // Queued after the stop had called off the others.
                    !BackgroundPart.START.mayRunNow() -> {
                        record.outcome = CANCELLED
                        applicationContext.notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                        clearStartingStatus()
                        Outcome.SUCCESS
                    }
                    // Every path over ADB writes a hidden debugging toggle back on; the watch asks for a start once
                    // nothing is hidden.
                    HidingWatchService.holdsBackStart(requestedMethod) -> {
                        record.outcome = DEFERRED_FOR_HIDING
                        applicationContext.notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                        clearStartingStatus()
                        Outcome.SUCCESS
                    }
                    else -> {
                        if (requestedMethod != ROOT) switchesMayBeLeftOn.set(true)
                        startServer()
                    }
                }
            } finally {
                releaseReservation()
                WirelessDebuggingRequest.release(applicationContext, record)
            }
        }
    }

    /** A method over ADB is a promise about the transport: none hands over to another. */
    private enum class Transport {
        WIRELESS,
        USB,
        LOOPBACK;

        companion object {
            /** Null for Root, which goes over none. */
            fun of(method: ShizukuSettings.StartMethod): Transport? =
                when (method) {
                    ShizukuSettings.StartMethod.USB -> USB
                    ShizukuSettings.StartMethod.LOOPBACK -> LOOPBACK
                    ShizukuSettings.StartMethod.WIRELESS -> WIRELESS
                    ShizukuSettings.StartMethod.ROOT -> null
                }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Every failure is reported to the user and answered by the host.
    private suspend fun startServer(): Outcome {
        // Said again for one that Android put off.
        StartStatusReporter.starting()
        var hunt: WirelessPortHunt? = null
        return try {
            val _ = withTimeoutOrNull(LEAVING_GRACE_MS) { ShizukuStateMachine.asFlow().awaitLeft() }
            when (val transport = Transport.of(requestedMethod)) {
                null -> attemptAsRoot()
                else -> attempt(transport) { hunt = it }
            }
        } catch (_: ServerCameException) {
            servedAlready()
        } catch (e: Exception) {
            val cancelled = e.asCancellation() ?: return failed(e)
            // With another start in flight, STARTING is that start's to end.
            if (cancelled !== e && inFlightCount.get() == 1) ShizukuStateMachine.markStartFailed()
            val state = host.stoppedState()
            notify(state)
            // Any other start that comes next has said so by now.
            if (state != STOPPED) clearStartingStatus()
            throw cancelled
        } finally {
            hunt?.close()
        }
    }

    /** Touches no debugging: neither the switches, nor the TCP port, nor the ADB key. */
    private suspend fun attemptAsRoot(): Outcome {
        notify(RUNNING)
        ShizukuStateMachine.tell(ServerInput.StartBegan(byUser))
        host.checkCancelled()
        // Before the server can be there.
        ShizukuSettings.setStartedWithRoot(true)
        RootStarter.start(record)
        try {
            Starter.waitForBinder()
        } catch (e: TimeoutException) {
            throw RootStartException(STARTER, e)
        }
        settled()
        return SUCCESS
    }

    /** The server is there: does what follows a start. */
    private suspend fun settled() {
        switchesMayBeLeftOn.set(false)
        // Asked before the binder, the server is not there yet and the pids read nothing.
        AdbStarter.recordStartedPids(record)

        applicationContext.notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
        StartStatusReporter.succeeded()
        reconcileAndApplyTogglesLater()
        WatchdogGuard.startSettled()
        record.outcome = STARTED
    }

    private suspend fun attempt(method: Transport, onHunt: (WirelessPortHunt) -> Unit): Outcome {
        notify(RUNNING)
        ShizukuSettings.setStartedWithRoot(false)
        val usb = method == USB
        val tcpModeWasOn = ShizukuSettings.getTcpMode()
        turnOnTcpModeForStart(applicationContext, requestedMethod)
        if (!tcpModeWasOn && ShizukuSettings.getTcpMode()) record.switched.add(TCP_MODE_ON)
        val tookUsbSwitch = prepareDebuggingToggles(method)
        val tcpPort = if (usb) usbTcpPort(tookUsbSwitch) else wirelessTcpPort()

        if (usb && Port.of(tcpPort) == null) return usbWithoutPort()

        // For Loopback the hunt is also what keeps adbd up, so it lives until the connection (or TCP port) is made.
        val found = findPort(method, tcpPort, onHunt)
        val hunt = found.hunt
        val choice = found.port
        if (method == LOOPBACK) keepKeyIfTcpPortFallback()

        val wanted = ShizukuSettings.getTcpPort()
        val target = if (needsTcpModePort(usb, choice.port, wanted)) openTcpModePort(choice, wanted, hunt) else choice
        if (target.port == wanted) hunt.close()

        notify(CONNECTING)
        // Cancelling does not interrupt the blocking calls below; without this a replaced start sends a second starter.
        host.checkCancelled()
        val started = connectAndStart(hunt, target, usb)
        hunt.close()
        Starter.waitForBinder()
        settled()
        checkServerStayed(started, usb)
        return SUCCESS
    }

    /**
     * Each method touches only its own toggle: forcing USB debugging on kills Shizuku on some devices in File Transfer
     * mode with the screen off. Writes swallow a missing WRITE_SECURE_SETTINGS so the start still tries to connect.
     * Returns whether Android took USB debugging.
     */
    private suspend fun prepareDebuggingToggles(method: Transport): Boolean {
        // Written unconditionally: Android 17 redacts the read to 0 for third-party apps.
        val tookUsbSwitch = method == USB && applicationContext.writeGlobalSetting(Settings.Global.ADB_ENABLED, 1)
        if (tookUsbSwitch) record.switched.add(USB_DEBUGGING_ON)
        when (method) {
            USB -> keepAdbKey()
            LOOPBACK -> prepareLoopback()
            // Bounced only before a search (see choosePort): bouncing first takes down a port that would answer.
            WIRELESS -> Unit
        }
        return tookUsbSwitch
    }

    private suspend fun prepareLoopback() {
        bounceIfRefusedWithoutWifi()
        val displaces = ClientWifi.hotspotDisplacesClient(applicationContext)
        val selinuxNotEnforced = AdbPortPersistence.selinuxNotEnforced()
        val tcpPortFallbackDevice = tcpPortFallback(displaces, selinuxNotEnforced)
        record.hotspotDisplacesWifi = displaces
        record.selinuxEnforced = !selinuxNotEnforced
        record.tcpPortFallback = tcpPortFallbackDevice
        record.tcpPortProperty = EnvironmentUtils.getAdbTcpPort().takeIf { it > 0 }
        // A key unused for a week is dropped by default, which would end the start without a network on a parked car.
        if (tcpPortFallbackDevice) keepAdbKey()
    }

    private fun keepAdbKey() {
        if (applicationContext.writeGlobalLongSetting(ADB_ALLOWED_CONNECTION_TIME, 0L)) {
            record.switched.add(ADB_KEY_KEPT)
        }
    }

    private suspend fun wirelessTcpPort(): Int {
        val tcpPort = EnvironmentUtils.getAdbTcpPort()
        val isUnwanted = tcpPort > 0 && !ShizukuSettings.getTcpMode()
        if (isUnwanted && EnvironmentUtils.wirelessDebuggingState() == OFF) {
            if (AdbStarter.stopTcp(tcpPort) == CLOSED) record.switched.add(TCP_PORT_CLOSED)
        }
        return tcpPort
    }

    /** Opens the port first where there is none, and is 0 when that fails. A start with USB is for no other port. */
    private suspend fun usbTcpPort(tookUsbSwitch: Boolean): Int {
        val port = Port.of(EnvironmentUtils.getAdbTcpPort())
        val isListening = port != null && AdbStarter.isPortListening(port.value)
        if (port != null && !StartTransport.opensPortOverWireless(port, isListening, tookUsbSwitch)) return port.value

        // A reboot clears the TCP port and only `tcpip` over a live connection reopens it: borrow the wireless one.
        notify(CONNECTING)
        return if (openTcpPortOverWireless()) EnvironmentUtils.getAdbTcpPort() else 0
    }

    private suspend fun openTcpPortOverWireless(): Boolean {
        val hunt = WirelessPortHunt(applicationContext, record, WirelessEnabling.Toggle)
        return try {
            val search = wirelessSearch(userTurn(hunt))
            // Only the search: once there is a port, the switch is on and has to stay on.
            val borrowed = if (search.asksUser) portFromUser(hunt, search.limitMs) else null
            AdbStarter.openTcpPort(
                applicationContext,
                ShizukuSettings.getTcpPort(),
                record,
                hunt = hunt,
                known = borrowed,
            )
        } finally {
            hunt.close()
        }
    }

    /** The wireless port that is there once the user turned the switch on; null when the search itself failed. */
    private suspend fun portFromUser(hunt: WirelessPortHunt, limitMs: Long): AdbEndpoint? {
        record.searches++
        val found = askingTheUser { AdbStarter.freshWirelessPort(emptySet(), limitMs, hunt, record) }
        if (found == null && record.searchError == null) {
            record.tcpPortOpen = NO_WIRELESS_PORT
            throw WirelessDebuggingOffException()
        }
        return found?.endpoint
    }

    private fun usbWithoutPort(): Outcome {
        record.outcome = FAILED
        record.failure = USB_WITHOUT_PORT
        StartStatusReporter.failed(applicationContext.usbStartNoPortMessage(), PORT)
        clearProgress()
        return FAILURE
    }

    private class PortFound(val hunt: WirelessPortHunt, val port: StartTransport.PortCandidate)

    /**
     * When Loopback loses adbd the moment it stops requesting wireless debugging, requests it again with a fresh search
     * up to [LOST_ADBD_ROUNDS] times: the worker's backoff is a minute.
     */
    private suspend fun findPort(
        method: Transport,
        tcpPort: Int,
        onHunt: (WirelessPortHunt) -> Unit,
    ): PortFound {
        repeat(LOST_ADBD_ROUNDS - 1) { round ->
            val hunt = newHunt(method).also(onHunt)
            try {
                return PortFound(hunt, choosePort(method, tcpPort, hunt))
            } catch (_: AdbdLostException) {
                hunt.close()
                // The user may have been asked for the switch, which is on.
                StartStatusReporter.starting()
                record.adbdLostRounds = round + 1
            }
        }
        val hunt = newHunt(method).also(onHunt)
        return PortFound(hunt, choosePort(method, tcpPort, hunt))
    }

    private fun newHunt(method: Transport): WirelessPortHunt {
        val onHotspotRefused = if (lockedStart) HotspotRefusal.FAIL else HotspotRefusal.KEEP_SEARCHING
        return WirelessPortHunt(
            applicationContext,
            record,
            enabling =
                if (method == LOOPBACK) WirelessEnabling.Requested(onHotspotRefused) else WirelessEnabling.Toggle,
            promoteForHotspot = { promoteForHotspot() },
            onForcing = { notify(REQUESTING_WIRELESS) },
            onWaitingForUnlock = { waitForUnlockInForeground() },
        )
    }

    private suspend fun choosePort(
        method: Transport,
        tcpPort: Int,
        hunt: WirelessPortHunt,
    ): StartTransport.PortCandidate {
        val usb = method == USB
        val live = liveCandidate(tcpPort)
        val parsed = Port.of(tcpPort)
        val tcp = parsed?.let { tcpCandidate(it) }
        val tcpPortListening = tcp != null && live?.port == tcpPort
        val useTcpPort =
            StartTransport.tcpPortInUse(
                usbMethod = usb,
                tlsSupported = EnvironmentUtils.isTlsSupported(),
                tcpPort = tcpPort,
                tcpMode = ShizukuSettings.getTcpMode(),
                portListening = tcpPortListening,
            )
        return when {
            usb -> checkNotNull(tcp) { "a USB start has a TCP port: attempt() ends one without" }
            live != null -> live
            useTcpPort && tcp != null -> tcp
            else -> {
                if (method == WIRELESS) bounceIfRefusedWithoutWifi()
                discover(method, parsed, hunt)
            }
        }
    }

    /** Ports worth asking before a search: a wireless port is random per boot, so remembering it saves the search. */
    private suspend fun liveCandidate(tcpPort: Int): StartTransport.PortCandidate? {
        // Readability of `service.adb.tls.port` is vendor SELinux policy, and unreadable reads as unset.
        val tlsProperty = EnvironmentUtils.getAdbTlsPort()
        record.tlsPortProperty = tlsProperty.takeIf { it > 0 }

        val candidates =
            StartTransport.candidatePorts(
                configured = tcpPort,
                tlsProperty = tlsProperty,
                remembered = rememberedPort(),
                appTcpPort = ShizukuSettings.getTcpPort(),
            )
        return candidates.firstOrNull { candidate ->
            AdbStarter.isPortListening(candidate.port).also { listening ->
                val verdict = if (listening) PortVerdict.ANSWERED else PortVerdict.NOT_ANSWERING
                record.ports.add(candidate.port, candidate.source.logged(), verdict)
            }
        }
    }

    private fun rememberedPort(): AdbEndpoint? {
        val lastPort = ShizukuSettings.getLastAdbPort()
        val verdict =
            StartTransport.rememberedPortVerdict(
                lastPort = lastPort,
                lastWasClassic = ShizukuSettings.getLastAdbTransport() == TCP,
                lastBoot = ShizukuSettings.getLastAdbPortBoot(),
                currentBoot = EnvironmentUtils.getBootCount(),
                appTcpPort = ShizukuSettings.getTcpPort(),
            )
        return when (verdict) {
            is Usable -> verdict.endpoint
            None -> null
            OtherBoot -> {
                record.ports.add(lastPort, REMEMBERED, FROM_ANOTHER_BOOT)
                null
            }
            UnknownBoot -> {
                record.ports.add(lastPort, REMEMBERED, NO_BOOT_RECORDED)
                null
            }
        }
    }

    /** Loopback requests for minutes, so its deadline is minutes too; the clock starts with discovery. */
    private suspend fun discover(
        method: Transport,
        tcpPort: Port?,
        hunt: WirelessPortHunt,
    ): StartTransport.PortCandidate {
        val loopback = method == LOOPBACK
        val turn = userTurn(hunt)
        val search = wirelessSearch(turn)
        return try {
            val found =
                if (search.asksUser)
                    askingTheUser { firstAnswering(hunt, search.limitMs, tcpPort?.takeIf { loopback }) }
                else firstAnswering(hunt, search.limitMs, tcpPort?.takeIf { loopback })
            found
                ?: throw when (turn) {
                    NONE -> NoPortException()
                    CONNECT_WIFI -> WifiMissingException()
                    TURN_ON_SWITCH -> WirelessDebuggingOffException()
                }
        } catch (e: TimeoutException) {
            tcpPortAfterNoDiscovery(StartTransport.portAfterSearch(turn, tcpPort), e)
        }
    }

    private suspend fun userTurn(hunt: WirelessPortHunt): StartTransport.UserTurn =
        StartTransport.userTurn(
            hunt.begin(),
            EnvironmentUtils.wirelessDebuggingState(),
            // A TV has wired networking.
            hasNetwork = EnvironmentUtils.isWifiConnected() || EnvironmentUtils.isTelevision(),
        )

    private fun wirelessSearch(turn: StartTransport.UserTurn): StartTransport.WirelessSearch =
        StartTransport.wirelessSearch(
            requestedMethod,
            turn,
            beforeUnlock = lockedStart,
        )

    /** Shows that the switch is for the user to turn on, for as long as [search] finds nothing. */
    private suspend fun <T> askingTheUser(search: suspend () -> T): T =
        searchWhileAsking(
            ask = {
                // Where Android hides the switch it may be on already, and the search then ends before this does.
                if (EnvironmentUtils.wirelessDebuggingState() == UNKNOWN) delay(SWITCH_UNKNOWN_MS)
                StartStatusReporter.waitingForWirelessDebugging()
                notify(TURN_ON_WIRELESS_DEBUGGING)
                promoteForHotspot()
            },
            untilServerComes = { ShizukuStateMachine.asFlow().awaitServer(serverRanBefore) },
            search,
            onFound = {
                StartStatusReporter.starting()
                notify(CONNECTING)
            },
        )

    /** TCP mode exists for a reboot with no Wi-Fi, so the kept TCP port is used when nothing was advertised. */
    private fun tcpPortAfterNoDiscovery(tcpPort: Port?, timeout: TimeoutException): StartTransport.PortCandidate =
        tcpCandidate(tcpPort ?: throw timeout)

    /** Discovery may be where the hotspot is first seen to take Wi-Fi down, so the fallback is asked again. */
    private fun keepKeyIfTcpPortFallback() {
        val fallbackNow =
            tcpPortFallback(
                ClientWifi.hotspotDisplacesClient(applicationContext),
                AdbPortPersistence.selinuxNotEnforced(),
            )
        if (fallbackNow) keepAdbKey()
    }

    /** Asked of the port itself: `service.adb.tcp.port` outlives adbd. */
    private suspend fun needsTcpModePort(usbMethod: Boolean, port: Int, wanted: Int): Boolean =
        !usbMethod && ShizukuSettings.getTcpMode() && port != wanted && !AdbStarter.isPortListening(wanted)

    /** Before the start: `tcpip` restarts adbd, which would take a freshly spawned server down with it. */
    private suspend fun openTcpModePort(
        choice: StartTransport.PortCandidate,
        wanted: Int,
        hunt: WirelessPortHunt,
    ): StartTransport.PortCandidate {
        // While starting, the old server dying in the restart is no crash.
        ShizukuStateMachine.tell(ServerInput.StartBegan(byUser))
        val opened = tryOpenTcpPort(wanted, choice.endpoint, hunt)
        logTcpPortReadBack(wanted)
        return if (opened) afterTcpPortOpened(choice, wanted) else choice
    }

    @Suppress("TooGenericExceptionCaught") // A port that cannot be opened leaves the start on the port it has.
    private suspend fun tryOpenTcpPort(wanted: Int, borrowed: AdbEndpoint, hunt: WirelessPortHunt): Boolean =
        try {
            AdbStarter.openTcpPort(applicationContext, wanted, record, known = borrowed, hunt = hunt)
        } catch (e: AdbPairingRequiredException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            record.tcpPortOpen = FAILED
            record.tcpPortOpenError = ErrorClass.of(e)
            false
        }

    /** adbd can take a moment longer than the open call waits. */
    private suspend fun logTcpPortReadBack(wanted: Int) {
        var readBack = EnvironmentUtils.getAdbTcpPort()
        var waited = 0L
        while (readBack != wanted && waited < TCP_PORT_READBACK_TIMEOUT_MS) {
            delay(TCP_PORT_READBACK_INTERVAL_MS)
            waited += TCP_PORT_READBACK_INTERVAL_MS
            readBack = EnvironmentUtils.getAdbTcpPort()
        }
        record.tcpPortWanted = wanted
        record.tcpPortReadBack = readBack.takeIf { it > 0 }
    }

    private suspend fun afterTcpPortOpened(
        choice: StartTransport.PortCandidate,
        wanted: Int,
    ): StartTransport.PortCandidate {
        val chosen = AdbStarter.firstListening(listOf(choice.port, wanted))
        if (chosen == null) {
            record.ports.add(choice.port, choice.source.logged(), NOT_ANSWERING)
            record.ports.add(wanted, APP_SETTING, NOT_ANSWERING)
        }
        val opened = Port.of(wanted)?.takeIf { chosen == wanted && wanted != choice.port }
        return opened?.let {
            StartTransport.PortCandidate(AdbEndpoint.ClassicTcp(it), APP_SETTING)
        } ?: choice
    }

    /** Runs port reconciliation and post-start toggle writes once the server has settled past [START_SETTLE_MS]. */
    private fun reconcileAndApplyTogglesLater() {
        settleScope.launch {
            delay(START_SETTLE_MS + SETTLE_RECHECK_MS)
            if (!Shizuku.pingBinder()) return@launch
            // Read now: the method may have changed during the settle window.
            val method = ShizukuSettings.getStartMethod()
            runCatching { AdbPortPersistence.reconcile(applicationContext, method) }
                .onFailure {
                    if (it is CancellationException) throw it
                    Log.event(AdbPortEvent(RECONCILE_FAILED, error = ErrorClass.of(it)))
                }
            if (Shizuku.pingBinder()) applyPostStartToggles(applicationContext)
        }
    }

    /**
     * The platform settles a just-requested debugging toggle by restarting adbd, taking the new server with it; a
     * second connect sticks. Independent of the watchdog setting.
     */
    private fun checkServerStayed(started: AdbEndpoint, usbMethod: Boolean) {
        settleScope.launch {
            delay(START_SETTLE_MS)
            if (Shizuku.pingBinder()) return@launch
            delay(SETTLE_RECHECK_MS)
            if (Shizuku.pingBinder()) return@launch
            if (!BackgroundPart.START.mayRunNow()) return@launch
            val again = Start(record.method, SECOND_CONNECT)
            if (startInProgress()) {
                again.outcome = SKIPPED_OTHER_START_UNDER_WAY
                Log.event(again, request)
                return@launch
            }

            // The server went away again within START_SETTLE_MS: once more, in flight like any start, so none begins
            // over it.
            reserveAttempt()
            try {
                val _ =
                    runCatching {
                            Log.work(again, request) {
                                AdbStarter.startAdb(applicationContext, started, again, openTcpPort = usbMethod)
                                Starter.waitForBinder()
                                AdbStarter.recordStartedPids(again)
                                again.outcome = STARTED
                                reconcileAndApplyTogglesLater()
                            }
                        }
                        .onFailure { if (it is CancellationException) throw it }
                        // startAdb set STARTING; left there, later starts join a start that already ended. With
                        // another start in flight, STARTING is that start's to end.
                        .onFailure { if (inFlightCount.get() == 1) ShizukuStateMachine.markStartFailed() }
            } finally {
                releaseReservation()
            }
        }
    }

    /** A server came another way while this start was on its way. */
    private fun servedAlready(): Outcome {
        switchesMayBeLeftOn.set(false)
        record.outcome = ALREADY_RUNNING
        StartStatusReporter.succeeded()
        clearProgress()
        reconcileAndApplyTogglesLater()
        return SUCCESS
    }

    private fun failed(e: Exception): Outcome {
        record.error = ErrorClass.of(e)
        record.failure = failureOf(e)
        if (e is RootStartException) WatchdogGuard.rootFailed()
        val running = ShizukuStateMachine.markStartFailed() == RUNNING
        if (lockedStart) {
            record.outcome = FAILED_WILL_RETRY
            return RETRY
        }
        if (running && !serverRanBefore) {
            record.error = null
            return servedAlready()
        }
        val (message, kind) = failureMessage(e)
        StartStatusReporter.failed(message, kind)
        when {
            // The card on Home says it to somebody who asked just now.
            e is RootStartException || e is WirelessDebuggingOffException || e is WifiMissingException ->
                if (!byUser) showErrorNotification(message, MainActivity::class.java)
            SILENT_FAILURES.none { it.isInstance(e) } ->
                showErrorNotification(
                    "$e. ${applicationContext.getString(R.string.wadb_error_notify_dev)}",
                    BugReportDialogActivity::class.java,
                )
        }

        if (running) {
            // The server that was to be replaced is still up.
            record.outcome = ALREADY_RUNNING
            record.error = null
            clearProgress()
            reconcileAndApplyTogglesLater()
            return SUCCESS
        }
        // Only the user can go on: to pair again, to give root, or to turn wireless debugging on.
        if (e is AdbPairingRequiredException || e is RootStartException || e is WirelessDebuggingOffException) {
            record.outcome = FAILED
            clearProgress()
            return FAILURE
        }
        record.outcome = if (lastAttempt) FAILED else FAILED_WILL_RETRY
        notify(AWAITING_RETRY)
        return RETRY
    }

    private fun clearProgress() = applicationContext.notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)

    private fun failureOf(e: Exception): StartFailure =
        when (e) {
            is AdbPairingRequiredException -> PAIRING_REQUIRED
            is RootStartException -> e.failure.logged
            is RootServerStaysException -> ROOT_SERVER_STAYS
            is WirelessDebuggingOffException -> WIRELESS_DEBUGGING_OFF
            is TimeoutException -> TIMED_OUT
            is AdbdLostException -> ADBD_LOST
            is SecurityException -> NOT_AUTHORISED
            is IOException -> CONNECTION_LOST
            else -> OTHER
        }

    private fun failureMessage(e: Exception): Pair<String, StartFailureKind> {
        fun generic(res: Int) = applicationContext.getString(res) to StartFailureKind.GENERIC
        val pairing = applicationContext.getString(R.string.start_failed_pairing_required) to StartFailureKind.PAIRING
        return when (e) {
            is AdbPairingRequiredException,
            // Pairing makes a new key where the old one cannot be read.
            is AdbKeyException -> pairing
            is RootStartException -> applicationContext.getString(e.failure.message) to StartFailureKind.ROOT
            is RootServerStaysException -> generic(R.string.start_failed_root_server_stays)
            is WirelessDebuggingOffException ->
                applicationContext.getString(R.string.start_failed_wireless_debugging_off) to StartFailureKind.SETTINGS
            is WifiMissingException ->
                applicationContext.getString(R.string.start_failed_wifi_required) to StartFailureKind.WIFI
            is TimeoutException ->
                generic(timeoutText(e, record.hotspotRefusal.takeIf { record.hotspot != Hotspot.UP }))
            is AdbdLostException -> generic(R.string.start_failed_adbd_lost)
            is SecurityException -> generic(R.string.start_failed_no_auth)
            is IOException -> generic(R.string.start_failed_connection_lost)
            // An adbd path not mapped above can still surface the TLS rejection as a raw SSL string.
            else ->
                if (TLS_REJECTIONS.any { e.localizedMessage.orEmpty().contains(it, ignoreCase = true) }) {
                    pairing
                } else {
                    (e.localizedMessage ?: e.javaClass.simpleName) to StartFailureKind.GENERIC
                }
        }
    }

    private class PortTries(var current: StartTransport.PortCandidate) {
        var searches = 0
        val failed = mutableSetOf<Int>()
    }

    /**
     * Connects and sends the starter, turning to a fresh wireless port (at most [MAX_FRESH_PORT_SEARCHES]) when adbd
     * restarted its wireless server under the one in hand. Nothing is retried once the starter is out: a second start
     * over a server coming up kills it. Returns the endpoint the starter went over.
     */
    private suspend fun connectAndStart(
        hunt: WirelessPortHunt,
        start: StartTransport.PortCandidate,
        usbMethod: Boolean,
    ): AdbEndpoint {
        val tries = PortTries(start)
        val progress = StartProgress()

        while (true) {
            val endpoint = tries.current.endpoint
            val wireless = endpoint.isWirelessDebugging
            val listening = !wireless || AdbStarter.isPortListening(endpoint.port.value)
            val rejection =
                if (decideBeforeConnect(wireless, listening, tries.searches) == SEARCH_AGAIN) {
                    PortVerdict.NOT_ANSWERING
                } else {
                    tryStart(endpoint, usbMethod, tries.searches, progress) ?: return endpoint
                }
            searchAgain(hunt, tries, rejection)
            host.checkCancelled()
        }
    }

    /** Null once the starter is sent, or why another port is worth trying. */
    @Suppress("TooGenericExceptionCaught") // Every failure is classified; one not worth another port is rethrown.
    private suspend fun tryStart(
        endpoint: AdbEndpoint,
        usbMethod: Boolean,
        searches: Int,
        progress: StartProgress,
    ): PortVerdict? =
        try {
            AdbStarter.startAdb(
                applicationContext,
                endpoint,
                record,
                openTcpPort = usbMethod,
                progress = progress,
                byUser = byUser,
                connectAttempts = if (endpoint.isWirelessDebugging && searches < MAX_FRESH_PORT_SEARCHES) 2 else 5,
            )
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: AdbEndpointRefusedException) {
            verdictOrRethrow(e, REFUSED, endpoint, searches, progress)
        } catch (e: Exception) {
            verdictOrRethrow(e, CONNECTION_FAILED, endpoint, searches, progress)
        }

    /** [verdict] when another port is worth trying after [e], else [e] rethrown. */
    private fun verdictOrRethrow(
        e: Exception,
        verdict: PortVerdict,
        endpoint: AdbEndpoint,
        searches: Int,
        progress: StartProgress,
    ): PortVerdict {
        val kind = classifyConnectFailure(e)
        record.connectFailure = kind.logged()
        val decision = decideAfterConnectFailure(endpoint.isWirelessDebugging, progress.starterSent, kind, searches)
        if (decision != SEARCH_AGAIN) throw e
        return verdict
    }

    private suspend fun searchAgain(hunt: WirelessPortHunt, tries: PortTries, rejection: PortVerdict) {
        val port = tries.current.port
        record.ports.add(port, tries.current.source.logged(), rejection)
        tries.failed += port
        tries.searches++
        record.searches++
        val fresh =
            AdbStarter.freshWirelessPort(
                tries.failed,
                AdbStarter.FRESH_PORT_TIMEOUT_MS,
                hunt,
                record,
            )
        if (fresh != null) {
            tries.current = fresh
        } else {
            // No other wireless port was announced: the one in hand gets a last try.
            tries.searches = MAX_FRESH_PORT_SEARCHES
        }
    }

    private fun waitForUnlockInForeground() {
        host.promoteToForegroundAsync()
        notify(WAITING_FOR_UNLOCK)
    }

    /** Android 12+ only grants the local-only hotspot to a foreground app. A refusal is logged; the start goes on. */
    private suspend fun promoteForHotspot() {
        runCatching { host.promoteToForeground() }
            .onFailure {
                if (it is CancellationException) throw it
                record.foregroundError = ErrorClass.of(it)
            }
    }

    private fun showErrorNotification(message: String, opens: Class<out Activity>) {
        val context = applicationContext
        val nm = ShizukuReceiverStarter.startChannel(context)
        val msgNotif = "${context.getString(startMethodLabelRes(requestedMethod))} · $message"
        val intent =
            Intent(context, opens).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        val notification =
            NotificationCompat.Builder(context, ShizukuReceiverStarter.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(context.getString(R.string.start_failed))
                .setContentText(msgNotif)
                .setContentIntent(context.pendingActivity(0, intent))
                .setAutoCancel(true)
                .setSilent(true)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msgNotif))
                .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    /**
     * The setting can read 1 while nothing serves: AdbDebuggingManager refused earlier without Wi-Fi and is never asked
     * again. With Wi-Fi now, the 0->1 bounce makes it check.
     */
    private suspend fun bounceIfRefusedWithoutWifi() {
        if (EnvironmentUtils.wirelessDebuggingState().mayBeOn && ClientWifi.isConnected(applicationContext)) {
            bounceWirelessDebugging()
        }
    }

    /**
     * SettingsProvider does not notify on writing the same value, so 1 over 1 never restarts adbd's wireless server.
     */
    private suspend fun bounceWirelessDebugging() {
        if (!WirelessDebuggingRequest.turnOff(applicationContext).took) return
        record.switched.add(WIRELESS_DEBUGGING_BOUNCED)
        try {
            delay(BOUNCE_MS)
        } finally {
            applicationContext.writeGlobalSetting("adb_wifi_enabled", 1)
        }
    }

    /**
     * The wireless port the search finds or, without a network, the classic port [LoopbackPortSearch] settles adbd on:
     * with no Wi-Fi AdbDebuggingManager refuses the wireless server, so no wireless port is ever advertised.
     */
    private suspend fun firstAnswering(
        hunt: WirelessPortHunt,
        deadlineMs: Long,
        probedPort: Port?,
    ): StartTransport.PortCandidate? = coroutineScope {
        val wireless = async { hunt.fresh(emptySet(), deadlineMs) }
        if (probedPort == null) return@coroutineScope wireless.await()
        val classic = async { withTimeoutOrNull(deadlineMs) { searchTcpPort(hunt, probedPort) } }
        val first = select {
            wireless.onAwait { it }
            classic.onAwait { it }
        }
        // The classic search closes the hunt when adbd answers, which ends the wireless search with nothing.
        val answer = first ?: if (wireless.isCompleted) classic.await() else wireless.await()
        coroutineContext.cancelChildren()
        answer
    }

    /** Throws [AdbdLostException] when adbd went away once the request ended; [findPort] requests it again. */
    private suspend fun searchTcpPort(hunt: WirelessPortHunt, port: Port): StartTransport.PortCandidate {
        var state = LoopbackPortSearch.start
        while (true) {
            val tick =
                LoopbackPortSearch.Tick(
                    now = SystemClock.elapsedRealtime(),
                    portAnswers = AdbStarter.isPortListening(port.value),
                    switch = EnvironmentUtils.wirelessDebuggingState(),
                )
            val step = LoopbackPortSearch.step(state, tick)
            when (step.effect) {
                BOUNCE -> bounceWirelessDebugging()
                STOP_REQUESTING -> hunt.close()
                null -> Unit
            }
            if (step.next::class != state::class) record.loopback.add(step.next.logged())
            state = step.next
            when (state) {
                AdbdReady -> return tcpCandidate(port)
                AdbdLost -> throw AdbdLostException(port.value)
                else -> delay(LoopbackPortSearch.TICK_MS)
            }
        }
    }

    companion object {
        /** Covers the platform settling a just-requested toggle; the reported server was gone within ~2 s. */
        private const val START_SETTLE_MS = 8_000L

        /** Outlives the worker on purpose: the check is about what happens after its work is done. */
        private val settleScope = guardedScope()

        /**
         * Starts in flight in this process; the watchdog waits on it so its 30 s poll does not replace a Loopback start
         * that needs minutes. A count, not a flag: a cancelled worker overlaps its successor.
         */
        private val inFlightCount = AtomicInteger(0)

        /** A start turns debugging on before its search, which brings no server when it fails or is called off. */
        private val switchesMayBeLeftOn = AtomicBoolean(false)

        /** Once for each start that came to nothing. */
        internal fun takeSwitchesLeftOn(): Boolean = switchesMayBeLeftOn.getAndSet(false)

        val inFlight: Boolean
            get() = inFlightCount.get() > 0

        @Volatile private var inFlightSince: Long = 0L

        fun inFlightAgeMs(): Long? = if (inFlight) SystemClock.elapsedRealtime() - inFlightSince else null

        /** A worker running, or the state machine within its STARTING grace (the watchdog's direct start). */
        fun startInProgress(): Boolean =
            inFlight || (ShizukuStateMachine.startingAgeMs()?.let { it < STARTING_GRACE_MS } == true)

        /** For a host that starts a moment after deciding to, so a request in between joins instead of duplicating. */
        fun reserveAttempt() {
            if (inFlightCount.getAndIncrement() == 0) inFlightSince = SystemClock.elapsedRealtime()
        }

        fun releaseReservation() {
            inFlightCount.updateAndGet { if (it > 0) it - 1 else 0 }
        }

        internal fun tcpCandidate(port: Port) =
            StartTransport.PortCandidate(AdbEndpoint.ClassicTcp(port), TCP_PORT_PROPERTY)

        private const val SETTLE_RECHECK_MS = 1_000L

        /** An announced port is found well within this. */
        private const val SWITCH_UNKNOWN_MS = 3_000L

        private const val TCP_PORT_READBACK_TIMEOUT_MS = 3000L
        private const val TCP_PORT_READBACK_INTERVAL_MS = 200L
        private const val BOUNCE_MS = 200L

        /** Requests of wireless debugging per attempt after losing adbd, the first included. */
        private const val LOST_ADBD_ROUNDS = 10

        private const val ADB_ALLOWED_CONNECTION_TIME = "adb_allowed_connection_time"

        private val TLS_REJECTIONS = listOf("CERTIFICATE_UNKNOWN", "CERTIFICATE_VERIFY_FAILED", "SSLV3_ALERT")

        // Pairing-required is already shown with a Pair action.
        private val SILENT_FAILURES =
            listOf(
                EOFException::class,
                SecurityException::class,
                TimeoutException::class,
                AdbPairingRequiredException::class,
                AdbdLostException::class,
                RootServerStaysException::class,
            )

        val NOTIFICATION_ID = NotificationId.START_WORK.value
    }
}

/**
 * Null for a failure of a start that is still wanted. A blocking call does not hear that its start was called off, and
 * fails later in a way of its own.
 */
internal suspend fun Exception.asCancellation(): CancellationException? =
    this as? CancellationException
        ?: if (currentCoroutineContext().isActive) null else CancellationException("the start was called off", this)

/** A server came while the start waited for the user, so there is nothing left to start. */
internal class ServerCameException : Exception("a server came while the start waited")

/** [onFound] comes after [ask] has ended, which could still say that the start waits. */
internal suspend fun <T> searchWhileAsking(
    ask: suspend () -> Unit,
    untilServerComes: suspend () -> Unit,
    search: suspend () -> T,
    onFound: suspend () -> Unit,
): T = coroutineScope {
    val asking = launch { ask() }
    val server = async { untilServerComes() }
    val searching = async { search() }
    val found =
        select<T> {
            server.onAwait { throw ServerCameException() }
            searching.onAwait { it }
        }
    server.cancel()
    asking.cancelAndJoin()
    onFound()
    found
}

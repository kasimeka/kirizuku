package moe.shizuku.manager.start

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbEndpoint
import moe.shizuku.manager.adb.AdbEndpointRefusedException
import moe.shizuku.manager.adb.AdbPairingRequiredException
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.adb.Port
import moe.shizuku.manager.adb.StartProgress
import moe.shizuku.manager.adb.WirelessPortHunt
import moe.shizuku.manager.adb.isWirelessDebugging
import moe.shizuku.manager.log.AdbPortEvent
import moe.shizuku.manager.log.AdbPortWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PortSource
import moe.shizuku.manager.log.PortVerdict
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.StartFailure
import moe.shizuku.manager.log.StartOutcome
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.log.Switched
import moe.shizuku.manager.log.TcpPortOpen
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.service.WatchdogGuard
import moe.shizuku.manager.settings.BugReportDialogActivity
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import rikka.shizuku.Shizuku

/**
 * One attempt to start the server over ADB, shared by the start worker and the locked-boot foreground service; the
 * [Host] is what differs between them. Retrying is the host's job.
 */
@Suppress("LongParameterList") // What the start record says about the attempt, each named at the call site.
class AdbStartRun(
    context: Context,
    private val host: Host,
    @param:ShizukuSettings.StartMethod private val requestedMethod: Int,
    trigger: StartTrigger,
    /** The request this attempt answers, which its record is filed under. */
    private val request: RecordId? = null,
    /** Begun before the first unlock: gives up at the first refusal and logs instead of notifying. */
    private val lockedStart: Boolean = false,
    attempt: Int? = null,
    /** The host will not retry a failure of this attempt. */
    private val lastAttempt: Boolean = false,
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

    private fun notify(state: WorkerState) = host.notify(state)

    /** [reserved]: the caller already called [reserveAttempt]. The reservation is released here either way. */
    suspend fun execute(reserved: Boolean = false): Outcome {
        if (!reserved) reserveAttempt()
        return Log.work(record, request) {
            try {
                // Every path below writes a hidden debugging toggle back on; the watch asks for a start once nothing
                // is hidden.
                if (HidingWatchService.holding()) {
                    record.outcome = StartOutcome.DEFERRED_FOR_HIDING
                    Outcome.SUCCESS
                } else {
                    startServer()
                }
            } finally {
                releaseReservation()
                WirelessDebuggingRequest.releaseHotspot()
                WirelessDebuggingRequest.restoreClientWifi(applicationContext)
            }
        }
    }

    /** A method is a promise about the transport: none hands over to another. */
    private enum class Transport {
        WIRELESS,
        USB,
        LOOPBACK;

        companion object {
            fun of(method: Int): Transport =
                when (method) {
                    ShizukuSettings.StartMethod.USB -> USB
                    ShizukuSettings.StartMethod.LOOPBACK -> LOOPBACK
                    else -> WIRELESS
                }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Every failure is reported to the user and answered by the host.
    private suspend fun startServer(): Outcome {
        var hunt: WirelessPortHunt? = null
        return try {
            attempt { hunt = it }
        } catch (e: CancellationException) {
            notify(host.stoppedState())
            throw e
        } catch (e: Exception) {
            failed(e)
        } finally {
            hunt?.close()
        }
    }

    private suspend fun attempt(onHunt: (WirelessPortHunt) -> Unit): Outcome {
        notify(WorkerState.RUNNING)
        val method = Transport.of(requestedMethod)
        val usb = method == Transport.USB
        val tcpModeWasOn = ShizukuSettings.getTcpMode()
        turnOnTcpModeForStart(applicationContext, requestedMethod)
        if (!tcpModeWasOn && ShizukuSettings.getTcpMode()) record.switched.add(Switched.TCP_MODE_ON)
        prepareDebuggingToggles(method)
        val tcpPort = tcpPortFor(usb)

        if (usb && Port.of(tcpPort) == null) return usbWithoutPort()

        // For Loopback the hunt is also what keeps adbd up, so it lives until the connection (or TCP port) is made.
        val found = findPort(method, tcpPort, onHunt)
        val hunt = found.hunt
        val choice = found.port
        if (method == Transport.LOOPBACK) keepKeyIfTcpPortFallback()

        val wanted = ShizukuSettings.getTcpPort()
        val target = if (needsTcpModePort(usb, choice.port, wanted)) openTcpModePort(choice, wanted, hunt) else choice
        if (target.port == wanted) hunt.close()

        notify(WorkerState.CONNECTING)
        // Cancelling does not interrupt the blocking calls below; without this a replaced start sends a second starter.
        host.checkCancelled()
        val started = connectAndStart(hunt, target, usb)
        hunt.close()
        Starter.waitForBinder()
        // Asked before the binder, the server is not there yet and the pids read nothing.
        AdbStarter.recordStartedPids(record)

        applicationContext.notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
        StartStatusReporter.succeeded()
        reconcilePortLater()
        checkServerStayed(started, usb)
        WatchdogGuard.startSettled()
        record.outcome = StartOutcome.STARTED
        return Outcome.SUCCESS
    }

    /**
     * Each method touches only its own toggle: forcing USB debugging on kills Shizuku on some devices in File Transfer
     * mode with the screen off. Writes swallow a missing WRITE_SECURE_SETTINGS so the start still tries to connect.
     */
    private suspend fun prepareDebuggingToggles(method: Transport) {
        val wirelessAlreadyEnabled = EnvironmentUtils.isWirelessDebuggingEnabled()
        when (method) {
            Transport.USB -> {
                // Written unconditionally: Android 17 redacts the read to 0 for third-party apps.
                applicationContext.writeGlobalSetting(Settings.Global.ADB_ENABLED, 1)
                record.switched.add(Switched.USB_DEBUGGING_ON)
                keepAdbKey()
            }
            Transport.LOOPBACK -> prepareLoopback(wirelessAlreadyEnabled)
            Transport.WIRELESS -> if (wirelessAlreadyEnabled) bounceWirelessDebugging()
        }
    }

    private suspend fun prepareLoopback(wirelessAlreadyEnabled: Boolean) {
        // The setting can read 1 while nothing serves: AdbDebuggingManager refused earlier without Wi-Fi and is never
        // asked again. The 0->1 bounce makes it check Wi-Fi now.
        if (wirelessAlreadyEnabled && EnvironmentUtils.isWifiConnected()) bounceWirelessDebugging()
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
        applicationContext.writeGlobalLongSetting(ADB_ALLOWED_CONNECTION_TIME, 0L)
        record.switched.add(Switched.ADB_KEY_KEPT)
    }

    private suspend fun tcpPortFor(usb: Boolean): Int {
        val tcpPort = EnvironmentUtils.getAdbTcpPort()
        // A USB start exists to use the TCP port, so TCP mode off does not close it there.
        val portUnwanted = !ShizukuSettings.getTcpMode() && !usb
        if (tcpPort > 0 && portUnwanted && !EnvironmentUtils.isWirelessDebuggingEnabled()) {
            if (AdbStarter.stopTcp(tcpPort) == AdbStarter.CloseOutcome.CLOSED)
                record.switched.add(Switched.TCP_PORT_CLOSED)
        }
        if (!usb || tcpPort > 0) return tcpPort

        // A reboot clears the TCP port and only `tcpip` over a live connection reopens it: borrow the wireless one.
        notify(WorkerState.CONNECTING)
        return if (AdbStarter.openTcpPort(applicationContext, ShizukuSettings.getTcpPort(), record)) {
            EnvironmentUtils.getAdbTcpPort()
        } else {
            tcpPort
        }
    }

    private fun usbWithoutPort(): Outcome {
        record.outcome = StartOutcome.FAILED
        record.failure = StartFailure.USB_WITHOUT_PORT
        StartStatusReporter.failed(applicationContext.usbStartNoPortMessage(), StartFailureKind.PORT)
        notify(WorkerState.AWAITING_RETRY)
        return Outcome.FAILURE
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
                record.adbdLostRounds = round + 1
            }
        }
        val hunt = newHunt(method).also(onHunt)
        return PortFound(hunt, choosePort(method, tcpPort, hunt))
    }

    private fun newHunt(method: Transport): WirelessPortHunt =
        WirelessPortHunt(
            applicationContext,
            record,
            requesting = method == Transport.LOOPBACK,
            promoteForHotspot = { promoteForHotspot() },
            onForcing = { notify(WorkerState.REQUESTING_WIRELESS) },
            onWaitingForUnlock = { waitForUnlockInForeground() },
            failFastOnHotspot = lockedStart,
        )

    private suspend fun choosePort(
        method: Transport,
        tcpPort: Int,
        hunt: WirelessPortHunt,
    ): StartTransport.PortCandidate {
        val usb = method == Transport.USB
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
            else -> discover(method, parsed, hunt)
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
                lastWasClassic = ShizukuSettings.getLastAdbTransport() == ShizukuSettings.ADB_TRANSPORT_TCP,
                lastBoot = ShizukuSettings.getLastAdbPortBoot(),
                currentBoot = EnvironmentUtils.getBootCount(),
                appTcpPort = ShizukuSettings.getTcpPort(),
            )
        return when (verdict) {
            is StartTransport.RememberedPort.Usable -> verdict.endpoint
            StartTransport.RememberedPort.None -> null
            StartTransport.RememberedPort.OtherBoot -> {
                record.ports.add(lastPort, PortSource.REMEMBERED, PortVerdict.FROM_ANOTHER_BOOT)
                null
            }
            StartTransport.RememberedPort.UnknownBoot -> {
                record.ports.add(lastPort, PortSource.REMEMBERED, PortVerdict.NO_BOOT_RECORDED)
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
        val loopback = method == Transport.LOOPBACK
        val deadline =
            when {
                lockedStart -> LOCKED_DISCOVERY_TIMEOUT_MS
                loopback -> LOOPBACK_DISCOVERY_TIMEOUT_MS
                else -> DISCOVERY_TIMEOUT_MS
            }
        return try {
            firstAnswering(hunt, deadline, probedPort = tcpPort?.takeIf { loopback })
                ?: throw TimeoutException("Timed out during mDNS port discovery")
        } catch (e: TimeoutException) {
            tcpPortAfterNoDiscovery(tcpPort, e)
        }
    }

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
        // STARTING makes the old server dying in the restart a no-op rather than a CRASHED (see setDead).
        ShizukuStateMachine.set(ShizukuStateMachine.State.STARTING)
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
            record.tcpPortOpen = TcpPortOpen.FAILED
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
            record.ports.add(choice.port, choice.source.logged(), PortVerdict.NOT_ANSWERING)
            record.ports.add(wanted, PortSource.APP_SETTING, PortVerdict.NOT_ANSWERING)
        }
        val opened = Port.of(wanted)?.takeIf { chosen == wanted && wanted != choice.port }
        return opened?.let {
            StartTransport.PortCandidate(AdbEndpoint.ClassicTcp(it), StartTransport.PortSource.APP_SETTING)
        } ?: choice
    }

    private fun reconcilePortLater() {
        settleScope.launch {
            delay(START_SETTLE_MS + SETTLE_RECHECK_MS)
            if (!Shizuku.pingBinder()) return@launch
            // Read now: the method may have changed during the settle window.
            val method = ShizukuSettings.getStartMethod()
            runCatching { AdbPortPersistence.reconcile(applicationContext, method) }
                .onFailure {
                    if (it is CancellationException) throw it
                    Log.event(AdbPortEvent(AdbPortWhat.RECONCILE_FAILED, error = ErrorClass.of(it)))
                }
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
            if (ShizukuSettings.getManuallyStopped()) return@launch
            val again = Start(record.method, StartTrigger.SECOND_CONNECT)
            if (startInProgress()) {
                again.outcome = StartOutcome.SKIPPED_OTHER_START_UNDER_WAY
                Log.event(again, request)
                return@launch
            }

            // The server went away again within START_SETTLE_MS: once more.
            val _ = runCatching {
                Log.work(again, request) {
                    AdbStarter.startAdb(applicationContext, started, again, openTcpPort = usbMethod)
                    Starter.waitForBinder()
                    AdbStarter.recordStartedPids(again)
                    again.outcome = StartOutcome.STARTED
                }
            }
        }
    }

    private fun failed(e: Exception): Outcome {
        record.error = ErrorClass.of(e)
        record.failure = failureOf(e)
        if (lockedStart) {
            record.outcome = StartOutcome.FAILED_WILL_RETRY
            ShizukuStateMachine.markStartFailed()
            return Outcome.RETRY
        }
        val (message, kind) = failureMessage(e)
        StartStatusReporter.failed(message, kind)
        if (SILENT_FAILURES.none { it.isInstance(e) }) showErrorNotification(applicationContext, e)

        val running = ShizukuStateMachine.markStartFailed() == ShizukuStateMachine.State.RUNNING
        if (running) {
            // Not a failure after all: the server is up.
            record.outcome = StartOutcome.ALREADY_RUNNING
            record.error = null
        } else {
            record.outcome = if (lastAttempt) StartOutcome.FAILED else StartOutcome.FAILED_WILL_RETRY
            notify(WorkerState.AWAITING_RETRY)
        }
        return if (running) Outcome.SUCCESS else Outcome.RETRY
    }

    private fun failureOf(e: Exception): StartFailure =
        when (e) {
            is AdbPairingRequiredException -> StartFailure.PAIRING_REQUIRED
            is TimeoutException -> StartFailure.TIMED_OUT
            is AdbdLostException -> StartFailure.ADBD_LOST
            is SecurityException -> StartFailure.NOT_AUTHORISED
            is IOException -> StartFailure.CONNECTION_LOST
            else -> StartFailure.OTHER
        }

    private fun failureMessage(e: Exception): Pair<String, StartFailureKind> {
        fun generic(res: Int) = applicationContext.getString(res) to StartFailureKind.GENERIC
        val pairing = applicationContext.getString(R.string.start_failed_pairing_required) to StartFailureKind.PAIRING
        return when (e) {
            is AdbPairingRequiredException -> pairing
            is TimeoutException -> timeoutMessage()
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

    private fun timeoutMessage(): Pair<String, StartFailureKind> =
        when (WirelessDebuggingRequest.lastFailure) {
            WirelessDebuggingRequest.HotspotFailure.INCOMPATIBLE_MODE ->
                "Start without Wi-Fi could not start a local-only hotspot (incompatible mode). Turn off Portable Hotspot / tethering and try again." to
                    StartFailureKind.GENERIC

            WirelessDebuggingRequest.HotspotFailure.TETHERING_DISALLOWED ->
                "Start without Wi-Fi could not start a local-only hotspot because tethering is disallowed on this device." to
                    StartFailureKind.GENERIC

            else ->
                applicationContext.getString(
                    if (applicationContext.hasWriteSecureSettings()) {
                        R.string.start_failed_no_port
                    } else {
                        R.string.start_failed_no_port_no_permission
                    },
                    // The installed name: a hidden copy has a different one from the build.
                    applicationContext.packageName,
                ) to StartFailureKind.GENERIC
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
                if (decideBeforeConnect(wireless, listening, tries.searches) == PortRetryDecision.SEARCH_AGAIN) {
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
                connectAttempts = if (endpoint.isWirelessDebugging && searches < MAX_FRESH_PORT_SEARCHES) 2 else 5,
            )
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: AdbEndpointRefusedException) {
            verdictOrRethrow(e, PortVerdict.REFUSED, endpoint, searches, progress)
        } catch (e: Exception) {
            verdictOrRethrow(e, PortVerdict.CONNECTION_FAILED, endpoint, searches, progress)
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
        if (decision != PortRetryDecision.SEARCH_AGAIN) throw e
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
                applicationContext,
                tries.failed,
                AdbStarter.FRESH_PORT_TIMEOUT_MS,
                hunt,
                record,
            )
        if (fresh != null) {
            tries.current = StartTransport.PortCandidate(fresh, StartTransport.PortSource.MDNS)
        } else {
            // No other wireless port was announced: the one in hand gets a last try.
            tries.searches = MAX_FRESH_PORT_SEARCHES
        }
    }

    private fun waitForUnlockInForeground() {
        host.promoteToForegroundAsync()
        notify(WorkerState.WAITING_FOR_UNLOCK)
    }

    /** Android 12+ only grants the local-only hotspot to a foreground app. A refusal is logged; the start goes on. */
    private suspend fun promoteForHotspot() {
        runCatching { host.promoteToForeground() }
            .onFailure {
                if (it is CancellationException) throw it
                record.foregroundError = ErrorClass.of(it)
            }
    }

    private fun showErrorNotification(context: Context, e: Exception) {
        val nm = ShizukuReceiverStarter.startChannel(context)
        val msgNotif =
            "${context.getString(startMethodLabelRes(requestedMethod))} · " +
                "$e. ${context.getString(R.string.wadb_error_notify_dev)}"
        val intent =
            Intent(context, BugReportDialogActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        val notification =
            NotificationCompat.Builder(context, ShizukuReceiverStarter.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(context.getString(R.string.wadb_error_title))
                .setContentText(msgNotif)
                .setContentIntent(context.pendingActivity(0, intent))
                .setSilent(true)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msgNotif))
                .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun wirelessSettingReadsOn(): Boolean =
        runCatching { Settings.Global.getInt(applicationContext.contentResolver, "adb_wifi_enabled", 0) == 1 }
            .getOrDefault(false)

    /**
     * SettingsProvider does not notify on writing the same value, so 1 over 1 never restarts adbd's wireless server.
     */
    private suspend fun bounceWirelessDebugging() {
        if (!applicationContext.writeGlobalSetting("adb_wifi_enabled", 0)) return
        record.switched.add(Switched.WIRELESS_DEBUGGING_BOUNCED)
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
        val wireless = async {
            hunt
                .fresh(emptySet(), deadlineMs)
                ?.let { Port.of(it) }
                ?.let {
                    StartTransport.PortCandidate(AdbEndpoint.WirelessDebugging(it), StartTransport.PortSource.MDNS)
                }
        }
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
                    settingOn = wirelessSettingReadsOn(),
                )
            val step = LoopbackPortSearch.step(state, tick)
            when (step.effect) {
                LoopbackPortSearch.Effect.BOUNCE -> bounceWirelessDebugging()
                LoopbackPortSearch.Effect.STOP_REQUESTING -> hunt.close()
                null -> Unit
            }
            if (step.next::class != state::class) record.loopback.add(step.next.logged())
            state = step.next
            when (state) {
                LoopbackPortSearch.AdbdReady -> return tcpCandidate(port)
                LoopbackPortSearch.AdbdLost -> throw AdbdLostException(port.value)
                else -> delay(LoopbackPortSearch.TICK_MS)
            }
        }
    }

    companion object {
        /** Covers the platform settling a just-requested toggle; the reported server was gone within ~2 s. */
        private const val START_SETTLE_MS = 8_000L

        /** Outlives the worker on purpose: the check is about what happens after its work is done. */
        private val settleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Starts in flight in this process; the watchdog waits on it so its 30 s poll does not replace a Loopback start
         * that needs minutes. A count, not a flag: a cancelled worker overlaps its successor.
         */
        private val inFlightCount = AtomicInteger(0)

        val inFlight: Boolean
            get() = inFlightCount.get() > 0

        @Volatile private var inFlightSince: Long = 0L

        fun inFlightAgeMs(): Long? = if (inFlight) SystemClock.elapsedRealtime() - inFlightSince else null

        /** A worker running, or the state machine within its STARTING grace (the watchdog's direct start). */
        fun startInProgress(): Boolean =
            inFlight ||
                (ShizukuStateMachine.startingAgeMs()?.let { it < ShizukuStateMachine.STARTING_GRACE_MS } == true)

        /** For a host that starts a moment after deciding to, so a request in between joins instead of duplicating. */
        fun reserveAttempt() {
            if (inFlightCount.getAndIncrement() == 0) inFlightSince = SystemClock.elapsedRealtime()
        }

        fun releaseReservation() {
            inFlightCount.updateAndGet { if (it > 0) it - 1 else 0 }
        }

        internal fun tcpCandidate(port: Port) =
            StartTransport.PortCandidate(AdbEndpoint.ClassicTcp(port), StartTransport.PortSource.TCP_PORT_PROPERTY)

        private const val SETTLE_RECHECK_MS = 1_000L

        /** Longer than Loopback's request window, so the request and the interface see it through. */
        private const val LOOPBACK_DISCOVERY_TIMEOUT_MS = 130_000L

        /** An estimate: before the unlock a long search is more likely stuck on the lock than about to succeed. */
        private const val LOCKED_DISCOVERY_TIMEOUT_MS = 30_000L

        private const val TCP_PORT_READBACK_TIMEOUT_MS = 3000L
        private const val TCP_PORT_READBACK_INTERVAL_MS = 200L
        private const val DISCOVERY_TIMEOUT_MS = 15_000L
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
            )

        const val NOTIFICATION_ID = 1448
    }
}

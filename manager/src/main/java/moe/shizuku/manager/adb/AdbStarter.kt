package moe.shizuku.manager.adb

import android.content.Context
import android.os.SystemClock
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.AdbTransport
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.PortSource
import moe.shizuku.manager.log.PortVerdict
import moe.shizuku.manager.log.Start
import moe.shizuku.manager.log.Switched
import moe.shizuku.manager.log.TcpPortClose
import moe.shizuku.manager.log.TcpPortCloseOutcome
import moe.shizuku.manager.log.TcpPortOpen
import moe.shizuku.manager.start.MAX_FRESH_PORT_SEARCHES
import moe.shizuku.manager.start.PortRetryDecision
import moe.shizuku.manager.start.classifyConnectFailure
import moe.shizuku.manager.start.decideAfterConnectFailure
import moe.shizuku.manager.start.logged
import moe.shizuku.manager.start.writeGlobalSetting
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand

private const val LOCALHOST = "127.0.0.1"

/** The ADB TLS handshake was rejected: the device is not paired with us. */
class AdbPairingRequiredException(message: String?, cause: Throwable?) : Exception(message, cause)

/** Before the starter is sent a failure may try another port; after it, a second start kills the server coming up. */
class StartProgress {
    @Volatile var starterSent = false
}

object AdbStarter {
    /**
     * @param connectAttempts callers with another port to turn to ask for fewer rather than spend ten seconds here.
     * @param openTcpPort open the TCP port even with TCP mode off: what a USB start needs for later starts.
     */
    @Suppress("LongParameterList") // Each caller names only the options it sets; the defaults do the rest.
    suspend fun startAdb(
        context: Context,
        endpoint: AdbEndpoint,
        start: Start,
        openTcpPort: Boolean = false,
        progress: StartProgress? = null,
        connectAttempts: Int = CONNECT_ATTEMPTS,
    ) {
        // adb_wifi_enabled is left alone: wireless debugging on lets Shizuku restart without USB or Wi-Fi.
        ShizukuStateMachine.set(ShizukuStateMachine.State.STARTING)

        withContext(Dispatchers.IO) {
            val key = loadKey()

            // Only with USB debugging already on, or restarts get tied to a toggle that is off; and only for a USB
            // start, or a wireless one gets reported as USB debugging.
            val usbDebugging = EnvironmentUtils.isAdbEnabled()
            val switchTo =
                Port.of(ShizukuSettings.getTcpPort())?.takeIf { openTcpPort && usbDebugging && it != endpoint.port }

            if (switchTo != null) switchToTcpMode(key, endpoint, switchTo, start)
            val active = switchTo?.let { AdbEndpoint.ClassicTcp(it) } ?: endpoint

            AdbClient(LOCALHOST, active, key).use { client ->
                connectWithRetry(client, connectAttempts)
                // A start replaced while it connected must not run a second starter over the replacement's.
                currentCoroutineContext().ensureActive()
                progress?.starterSent = true
                client.runStarter(start)
            }

            recordStart(context, active, start)
        }
    }

    private fun loadKey(): AdbKey =
        runCatching { appAdbKey() }
            .getOrElse { if (it is CancellationException) throw it else throw AdbKeyException(it) }

    private suspend fun switchToTcpMode(key: AdbKey, endpoint: AdbEndpoint, tcpPort: Port, start: Start) {
        AdbClient(LOCALHOST, endpoint, key).use { client ->
            client.connectForPairing()

            start.switched.add(Switched.ADBD_SWITCHED_TO_TCP)
            try {
                client.command("tcpip:${tcpPort.value}")
            } catch (_: EOFException) {
                // adbd restarts and drops the connection.
            } catch (_: SocketException) {
                // The same restart, seen as a reset.
            }

            if (!waitForPortAvailable(LOCALHOST, tcpPort.value)) {
                start.ports.add(tcpPort.value, PortSource.APP_SETTING, PortVerdict.NOT_ANSWERING)
            }
        }
    }

    /** The output arrives in chunks, so it is collected up to each newline, and each line read into [start]. */
    private fun AdbClient.runStarter(start: Start) {
        val lines = StarterLineBuffer { start.note(it) }
        command("shell:${Starter.internalCommand}") { lines.append(String(it)) }
        lines.flush()
    }

    private fun recordStart(context: Context, active: AdbEndpoint, start: Start) {
        val viaTcp = !active.isWirelessDebugging
        val activePort = active.port.value
        ShizukuSettings.setLastAdbTransport(
            if (viaTcp) ShizukuSettings.ADB_TRANSPORT_TCP else ShizukuSettings.ADB_TRANSPORT_TLS
        )
        // Over the TCP port wireless debugging no longer carries the server; Loopback still needs the toggle.
        if (viaTcp && ShizukuSettings.getAutoDisableWirelessDebugging() && !ShizukuSettings.startsOverLoopback()) {
            val disabled = context.writeGlobalSetting("adb_wifi_enabled", 0)
            start.switched.add(
                if (disabled) Switched.WIRELESS_DEBUGGING_OFF_AFTER else Switched.WIRELESS_DEBUGGING_OFF_AFTER_FAILED
            )
        }
        ShizukuSettings.setLastAdbPort(activePort)
        ShizukuSettings.setLastAdbPortBoot(EnvironmentUtils.getBootCount())
        start.port = activePort
        start.transport = if (viaTcp) AdbTransport.TCP else AdbTransport.TLS
    }

    // The last successful start, so the next one can say whether adbd restarted under the server in between.
    @Volatile private var lastServerPid = 0
    @Volatile private var lastAdbdPid = 0
    @Volatile private var lastStartAt = 0L

    /** Best effort, and after the binder: at the command's return the server does not exist yet. */
    internal suspend fun recordStartedPids(start: Start) =
        withContext(Dispatchers.IO) {
            readPids(start)
        }

    private fun readPids(start: Start) {
        // No number means the shell did not answer, not that there is no such process.
        val server = runShellCommand("pidof shizuku_server")?.trim()?.toIntOrNull() ?: 0
        val adbd = runShellCommand("pidof adbd")?.trim()?.toIntOrNull() ?: 0

        if (server != 0) start.serverPid = server
        if (adbd != 0) start.adbdPid = adbd
        if (lastStartAt > 0L && lastServerPid != 0) {
            start.previousServerRanS = (SystemClock.elapsedRealtime() - lastStartAt) / MILLIS_PER_SECOND
            if (adbd != 0 && lastAdbdPid != 0) start.adbdRestarted = adbd != lastAdbdPid
        }

        lastServerPid = server
        lastAdbdPid = adbd
        lastStartAt = SystemClock.elapsedRealtime()
    }

    enum class CloseOutcome {
        CLOSED,
        NOT_LISTENING,
        KEY_STORE,
        FAILED,
    }

    /** Sends `usb:` unconditionally; callers confirm with the user first. */
    suspend fun stopTcp(port: Int): CloseOutcome =
        withContext(Dispatchers.IO) {
            val tcpPort = Port.of(port) ?: return@withContext CloseOutcome.NOT_LISTENING

            // Resolved by update() below; a STOPPING left behind would suppress the watchdog's dead-check.
            ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPING)

            val result = runCatching {
                AdbClient(LOCALHOST, AdbEndpoint.ClassicTcp(tcpPort), appAdbKey()).use { client ->
                    connectWithRetry(client)
                    client.command("usb:")
                }
            }
            val failure = result.exceptionOrNull()
            val outcome =
                when {
                    failure == null -> CloseOutcome.CLOSED
                    failure is AdbKeyException -> CloseOutcome.KEY_STORE
                    else -> CloseOutcome.FAILED
                }

            ShizukuStateMachine.update()
            Log.event(TcpPortClose(port, outcome.logged(), failure?.let(ErrorClass::of)))
            outcome
        }

    private fun CloseOutcome.logged(): TcpPortCloseOutcome =
        when (this) {
            CloseOutcome.CLOSED -> TcpPortCloseOutcome.CLOSED
            CloseOutcome.NOT_LISTENING -> TcpPortCloseOutcome.NOT_LISTENING
            CloseOutcome.KEY_STORE -> TcpPortCloseOutcome.KEY_STORE
            CloseOutcome.FAILED -> TcpPortCloseOutcome.FAILED
        }

    /**
     * Opens the TCP port over a borrowed wireless connection (only `tcpip` over a live one can, and a reboot clears
     * it). False when there is nothing to borrow; throws [AdbPairingRequiredException] when pairing is needed first.
     *
     * [known] is used as it is when it answers (the search has failed on phones whose port answered all along);
     * otherwise fresh wireless ports are searched for, at most [MAX_FRESH_PORT_SEARCHES], never the same twice. [hunt]
     * is the caller's search, which for Loopback is also what keeps the port alive.
     */
    suspend fun openTcpPort(
        context: Context,
        port: Int,
        start: Start,
        known: AdbEndpoint? = null,
        hunt: WirelessPortHunt? = null,
    ): Boolean =
        withContext(Dispatchers.IO) {
            // Loopback brings up its own interface, so it gets its chance without Wi-Fi.
            if (!EnvironmentUtils.isWifiConnected() && !ShizukuSettings.startsOverLoopback()) {
                start.tcpPortOpen = TcpPortOpen.NO_WIFI_TO_BORROW
                return@withContext false
            }

            context.writeGlobalSetting("adb_wifi_enabled", 1)

            val key = appAdbKey()
            val rounds = WirelessPortRounds(context, hunt, start)
            var candidate = known

            // Each round after the first is a search the previous failure paid for.
            repeat(MAX_FRESH_PORT_SEARCHES + 1) {
                val borrowed =
                    rounds.next(candidate)
                        ?: run {
                            start.tcpPortOpen = TcpPortOpen.NO_WIRELESS_PORT
                            return@withContext false
                        }
                when (openOver(key, borrowed, port, rounds.searches, start)) {
                    OpenAttempt.SENT -> {
                        val available = waitForPortAvailable(LOCALHOST, port)
                        start.tcpPortOpen = if (available) TcpPortOpen.OPENED else TcpPortOpen.NOT_LISTENING_AFTER
                        if (available) start.switched.add(Switched.TCP_PORT_OPENED)
                        return@withContext available
                    }
                    OpenAttempt.TRY_ANOTHER_PORT -> {
                        rounds.failed += borrowed.port.value
                        candidate = null
                    }
                    OpenAttempt.FAILED -> return@withContext false
                }
            }
            false
        }

    private class WirelessPortRounds(
        private val context: Context,
        private val hunt: WirelessPortHunt?,
        private val start: Start,
    ) {
        val failed = mutableSetOf<Int>()
        var searches = 0
            private set

        /** [candidate] when it answers, else a fresh wireless port, or null when no search is left. */
        suspend fun next(candidate: AdbEndpoint?): AdbEndpoint? {
            if (candidate != null && isPortListening(candidate.port.value)) return candidate
            if (candidate != null) {
                start.ports.add(candidate.port.value, PortSource.REMEMBERED, PortVerdict.NOT_ANSWERING)
                failed += candidate.port.value
            }
            if (searches >= MAX_FRESH_PORT_SEARCHES) return null
            searches++
            start.searches++
            return freshWirelessPort(context, failed, FRESH_PORT_TIMEOUT_MS, hunt, start)
        }
    }

    private enum class OpenAttempt {
        SENT,
        TRY_ANOTHER_PORT,
        FAILED,
    }

    /** Throws [AdbPairingRequiredException] when another port would not change that answer. */
    // classifyConnectFailure decides; the socket, TLS and protocol layers each throw their own kind.
    @Suppress("TooGenericExceptionCaught")
    private fun openOver(key: AdbKey, borrowed: AdbEndpoint, port: Int, searchesUsed: Int, start: Start): OpenAttempt {
        // Once `tcpip:` is out adbd is restarting, and sending it again would restart it over the new port.
        var tcpipSent = false
        return try {
            AdbClient(LOCALHOST, borrowed, key).use { client ->
                client.connectForPairing()
                tcpipSent = true
                client.commandRestartingAdbd("tcpip:$port")
            }
            OpenAttempt.SENT
        } catch (e: AdbPairingRequiredException) {
            if (retryableOpen(e, searchesUsed, tcpipSent, start)) OpenAttempt.TRY_ANOTHER_PORT else throw e
        } catch (e: Exception) {
            if (retryableOpen(e, searchesUsed, tcpipSent, start)) {
                OpenAttempt.TRY_ANOTHER_PORT
            } else {
                start.tcpPortOpen = TcpPortOpen.FAILED
                start.tcpPortOpenError = ErrorClass.of(e)
                OpenAttempt.FAILED
            }
        }
    }

    /** The connection dying is the expected outcome; Conscrypt reports the restart's TLS reset as an SSLException. */
    private fun AdbClient.commandRestartingAdbd(cmd: String) {
        try {
            command(cmd)
        } catch (_: EOFException) {
            // The restart closed the connection.
        } catch (_: SocketException) {
            // The restart reset it.
        } catch (_: SSLException) {
            // The restart reset the TLS session.
        }
    }

    private fun retryableOpen(e: Exception, searchesUsed: Int, commandSent: Boolean, start: Start): Boolean {
        val kind = classifyConnectFailure(e)
        start.connectFailure = kind.logged()
        val decision =
            decideAfterConnectFailure(
                wireless = true,
                commandSent = commandSent,
                failure = kind,
                searchesUsed = searchesUsed,
            )
        return decision == PortRetryDecision.SEARCH_AGAIN
    }

    /**
     * The latest announced wireless port not in [exclude] (latest, so a replaced port is not handed out), or null
     * within [timeoutMs]. Without [hunt] a search is made and ended for this call. A failed search is null: every
     * caller can carry on without one.
     */
    // fresh() rethrows whatever ended the hunt, and every failure means the same here.
    @Suppress("TooGenericExceptionCaught")
    suspend fun freshWirelessPort(
        context: Context,
        exclude: Set<Int>,
        timeoutMs: Long,
        hunt: WirelessPortHunt?,
        start: Start,
    ): AdbEndpoint.WirelessDebugging? {
        val search = hunt ?: WirelessPortHunt(context, start, requesting = false)
        return try {
            search.fresh(exclude, timeoutMs)?.let { Port.of(it) }?.let { AdbEndpoint.WirelessDebugging(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            start.searchError = ErrorClass.of(e)
            null
        } finally {
            if (hunt == null) search.close()
        }
    }

    const val FRESH_PORT_TIMEOUT_MS = 10_000L

    /** `service.adb.tcp.port` outlives adbd, so only a connect says whether a port is there. */
    suspend fun isPortListening(port: Int, host: String = LOCALHOST): Boolean =
        withContext(Dispatchers.IO) {
            if (port <= 0) return@withContext false
            runCatching {
                    Socket().use { it.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS) }
                }
                .isSuccess
        }

    suspend fun firstListening(candidates: List<Int>, host: String = LOCALHOST): Int? =
        candidates.filter { it > 0 }.distinct().firstOrNull { isPortListening(it, host) }

    /** Loopback refuses at once when nothing listens; this only bounds a socket that never answers. */
    private const val CONNECT_TIMEOUT_MS = 250

    private const val PORT_POLL_INTERVAL_MS = 300L

    private suspend fun waitForPortAvailable(
        host: String,
        port: Int,
        timeoutMs: Long = 15_000L,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                try {
                    Socket(host, port).use {
                        return@withContext true
                    }
                } catch (_: IOException) {
                    delay(PORT_POLL_INTERVAL_MS)
                }
            }
            false
        }

    private fun Throwable.isCertificateUnknown(): Boolean {
        val text = message ?: return false
        return text.contains("CERTIFICATE_UNKNOWN", ignoreCase = true) ||
            text.contains("SSLV3_ALERT", ignoreCase = true)
    }

    /** Every connection goes through here, so a TLS rejection always surfaces as [AdbPairingRequiredException]. */
    private fun AdbClient.connectForPairing() {
        try {
            connect()
        } catch (e: SSLException) {
            throw pairingRequired(e)
        } catch (e: IOException) {
            throw if (e.isCertificateUnknown()) pairingRequired(e) else e
        }
    }

    private fun pairingRequired(e: Exception): AdbPairingRequiredException = AdbPairingRequiredException(e.message, e)

    private const val CONNECT_ATTEMPTS = 5

    private const val MILLIS_PER_SECOND = 1000L

    /** Each retry waits this much longer than the one before. */
    private const val CONNECT_RETRY_STEP_MS = 1000L

    private suspend fun connectWithRetry(client: AdbClient, maxAttempts: Int = CONNECT_ATTEMPTS) {
        repeat(maxAttempts - 1) { attempt ->
            delay(CONNECT_RETRY_STEP_MS * attempt)
            val failure = runCatching { client.connectForPairing() }.exceptionOrNull() ?: return
            if (!failure.isWorthRetrying()) throw failure
        }
        delay(CONNECT_RETRY_STEP_MS * (maxAttempts - 1))
        client.connectForPairing()
    }

    /**
     * Retrying cannot make the device trust our key, and only hides the reason behind a dead-socket error; a refused
     * endpoint answers the same way again.
     */
    private fun Throwable.isWorthRetrying(): Boolean =
        this is Exception &&
            this !is SocketTimeoutException &&
            this !is AdbPairingRequiredException &&
            this !is AdbEndpointRefusedException
}

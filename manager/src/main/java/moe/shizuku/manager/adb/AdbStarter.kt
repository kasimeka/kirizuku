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
import moe.shizuku.manager.start.MAX_FRESH_PORT_SEARCHES
import moe.shizuku.manager.start.PortRetryDecision
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.start.WirelessPortLog
import moe.shizuku.manager.start.classifyConnectFailure
import moe.shizuku.manager.start.decideAfterConnectFailure
import moe.shizuku.manager.start.writeGlobalSetting
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.BootTimeline
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.runShellCommand

private const val TAG = "AdbStarter"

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
    suspend fun startAdb(
        context: Context,
        port: Int,
        openTcpPort: Boolean = false,
        progress: StartProgress? = null,
        connectAttempts: Int = CONNECT_ATTEMPTS,
    ) {
        // adb_wifi_enabled is left alone: wireless debugging on lets Shizuku restart without USB or Wi-Fi.
        ShizukuStateMachine.set(ShizukuStateMachine.State.STARTING)

        withContext(Dispatchers.IO) {
            val key = loadKey()

            val tcpPort = ShizukuSettings.getTcpPort()
            // Only with USB debugging already on, or restarts get tied to a toggle that is off; and only for a USB
            // start, or a wireless one gets reported as USB debugging.
            val usbDebugging = EnvironmentUtils.isAdbEnabled()
            val switchToTcp = openTcpPort && usbDebugging && port != tcpPort
            val viaTcp =
                switchToTcp ||
                    !EnvironmentUtils.isTlsSupported() ||
                    (port > 0 && port == EnvironmentUtils.getAdbTcpPort())

            Diag.info(
                TAG,
                "Start on port $port, TCP mode: ${ShizukuSettings.getTcpMode()}, " +
                    "USB debugging: $usbDebugging, opening the ADB port: $openTcpPort",
            )

            if (switchToTcp) switchToTcpMode(key, port, tcpPort)
            val activePort = if (switchToTcp) tcpPort else port

            AdbClient(LOCALHOST, activePort, key).use { client ->
                connectWithRetry(client, connectAttempts)
                // A start replaced while it connected must not run a second starter over the replacement's.
                currentCoroutineContext().ensureActive()
                progress?.starterSent = true
                client.runStarter()
            }

            recordStart(context, activePort, viaTcp)
        }
    }

    private fun loadKey(): AdbKey =
        runCatching { appAdbKey() }
            .getOrElse { if (it is CancellationException) throw it else throw AdbKeyException(it) }

    private suspend fun switchToTcpMode(key: AdbKey, port: Int, tcpPort: Int) {
        AdbClient(LOCALHOST, port, key).use { client ->
            client.connectForPairing()

            Diag.info(TAG, "Switching adbd to TCP mode on port $tcpPort, which restarts adbd")
            try {
                client.command("tcpip:$tcpPort")
            } catch (_: EOFException) {
                // adbd restarts and drops the connection.
            } catch (_: SocketException) {
                // The same restart, seen as a reset.
            }

            if (!waitForPortAvailable(LOCALHOST, tcpPort)) {
                Diag.warn(TAG, "Timed out waiting for ADB to listen on TCP port $tcpPort")
            }
        }
    }

    /** The output arrives in chunks, so it is collected up to each newline for the log. */
    private fun AdbClient.runStarter() {
        val lines = StarterLineBuffer { Diag.info(TAG, "Starter: $it") }
        command("shell:${Starter.internalCommand}") { lines.append(String(it)) }
        lines.flush()
    }

    private fun recordStart(context: Context, activePort: Int, viaTcp: Boolean) {
        ShizukuSettings.setLastAdbTransport(
            if (viaTcp) ShizukuSettings.ADB_TRANSPORT_TCP else ShizukuSettings.ADB_TRANSPORT_TLS
        )
        // Over the TCP port wireless debugging no longer carries the server; Loopback still needs the toggle.
        if (viaTcp && ShizukuSettings.getAutoDisableWirelessDebugging() && !ShizukuSettings.startsOverLoopback()) {
            val disabled = context.writeGlobalSetting("adb_wifi_enabled", 0)
            Diag.info(
                TAG,
                if (disabled) {
                    "Disabled wireless debugging after the TCP start"
                } else {
                    "Could not disable wireless debugging after the TCP start"
                },
            )
        }
        ShizukuSettings.setLastAdbPort(activePort)
        ShizukuSettings.setLastAdbPortBoot(EnvironmentUtils.getBootCount())
        Diag.info(
            TAG,
            "Server started over ${if (viaTcp) "the TCP port" else "the wireless port"}" +
                " on port $activePort" +
                BootTimeline.suffix(),
        )
    }

    // The last successful start, so the next one can say whether adbd restarted under the server in between.
    @Volatile private var lastServerPid = 0
    @Volatile private var lastAdbdPid = 0
    @Volatile private var lastStartAt = 0L

    /** Best effort, and after the binder: at the command's return the server does not exist yet. */
    internal suspend fun logStartedPids(port: Int) =
        withContext(Dispatchers.IO) {
            readAndLogPids(port)
        }

    private fun readAndLogPids(port: Int) {
        val serverOut = runShellCommand("pidof shizuku_server")
        val adbdOut = runShellCommand("pidof adbd")
        val server = serverOut?.trim()?.toIntOrNull() ?: 0
        val adbd = adbdOut?.trim()?.toIntOrNull() ?: 0

        // A zero means the shell did not answer, not that there is no such process.
        if (server == 0 || adbd == 0) {
            Diag.warn(
                TAG,
                "Could not read the pids (shizuku_server: '${serverOut.orEmpty()}', " + "adbd: '${adbdOut.orEmpty()}')",
            )
        }

        val previous =
            if (lastStartAt > 0L && lastServerPid != 0) {
                val ran = (SystemClock.elapsedRealtime() - lastStartAt) / 1000
                val adbdChange =
                    when {
                        adbd == 0 || lastAdbdPid == 0 -> "adbd unknown"
                        adbd != lastAdbdPid -> "adbd restarted ($lastAdbdPid -> $adbd)"
                        else -> "adbd unchanged ($adbd)"
                    }
                ", previous server $lastServerPid ran ${ran}s, $adbdChange"
            } else {
                ""
            }

        Diag.info(TAG, "Pids on port $port: server $server, adbd $adbd$previous")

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
            if (port <= 0) return@withContext CloseOutcome.NOT_LISTENING

            // Resolved by update() below; a STOPPING left behind would suppress the watchdog's dead-check.
            ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPING)

            val outcome =
                runCatching {
                        AdbClient(LOCALHOST, port, appAdbKey()).use { client ->
                            connectWithRetry(client)
                            client.command("usb:")
                        }
                    }
                    .fold(
                        onSuccess = { CloseOutcome.CLOSED },
                        onFailure = { throwable ->
                            Diag.warn(TAG, "closing port $port failed", throwable)
                            if (throwable is AdbKeyException) CloseOutcome.KEY_STORE else CloseOutcome.FAILED
                        },
                    )

            ShizukuStateMachine.update()
            Diag.info(TAG, "closing port $port: $outcome")
            outcome
        }

    /**
     * Opens the TCP port over a borrowed wireless connection (only `tcpip` over a live one can, and a reboot clears
     * it). False when there is nothing to borrow; throws [AdbPairingRequiredException] when pairing is needed first.
     *
     * [knownWirelessPort] is used as it is when it answers (the search has failed on phones whose port answered all
     * along); otherwise fresh ports are searched for, at most [MAX_FRESH_PORT_SEARCHES], never the same twice. [hunt]
     * is the caller's search, which for Loopback is also what keeps the port alive.
     */
    suspend fun openTcpPort(
        context: Context,
        port: Int,
        knownWirelessPort: Int? = null,
        hunt: WirelessPortHunt? = null,
    ): Boolean =
        withContext(Dispatchers.IO) {
            // Loopback brings up its own interface, so it gets its chance without Wi-Fi.
            if (!EnvironmentUtils.isWifiConnected() && !ShizukuSettings.startsOverLoopback()) {
                Diag.info(TAG, "Not opening the ADB port: no Wi-Fi connection to borrow")
                return@withContext false
            }

            context.writeGlobalSetting("adb_wifi_enabled", 1)

            val key = appAdbKey()
            val rounds = WirelessPortRounds(context, hunt)
            var candidate = knownWirelessPort

            // Each round after the first is a search the previous failure paid for.
            repeat(MAX_FRESH_PORT_SEARCHES + 1) {
                val wirelessPort =
                    rounds.next(candidate)
                        ?: run {
                            Diag.warn(TAG, "Not opening the ADB port: no wireless debugging port was found")
                            return@withContext false
                        }
                when (openOver(key, wirelessPort, port, rounds.searches)) {
                    OpenAttempt.SENT -> {
                        val available = waitForPortAvailable(LOCALHOST, port)
                        Diag.info(TAG, "ADB port $port open: $available")
                        return@withContext available
                    }
                    OpenAttempt.TRY_ANOTHER_PORT -> {
                        rounds.failed += wirelessPort
                        candidate = null
                    }
                    OpenAttempt.FAILED -> return@withContext false
                }
            }
            false
        }

    private class WirelessPortRounds(private val context: Context, private val hunt: WirelessPortHunt?) {
        val failed = mutableSetOf<Int>()
        var searches = 0
            private set

        /** [candidate] when it answers, else a fresh port, or null when no search is left. */
        suspend fun next(candidate: Int?): Int? {
            if (candidate != null && isPortListening(candidate)) return candidate
            if (candidate != null) {
                WirelessPortLog.rejected(candidate, StartTransport.PortSource.REMEMBERED, "nothing answers on it")
                failed += candidate
            }
            if (searches >= MAX_FRESH_PORT_SEARCHES) return null
            searches++
            WirelessPortLog.searching(
                if (candidate != null) "port $candidate does not answer" else "no wireless port is known"
            )
            return freshWirelessPort(context, failed, FRESH_PORT_TIMEOUT_MS, hunt)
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
    private fun openOver(key: AdbKey, wirelessPort: Int, port: Int, searchesUsed: Int): OpenAttempt {
        // Once `tcpip:` is out adbd is restarting, and sending it again would restart it over the new port.
        var tcpipSent = false
        return try {
            Diag.info(
                TAG,
                "Opening the ADB port $port over the wireless connection on $wirelessPort, which restarts adbd",
            )
            AdbClient(LOCALHOST, wirelessPort, key).use { client ->
                client.connectForPairing()
                tcpipSent = true
                client.commandRestartingAdbd("tcpip:$port")
            }
            OpenAttempt.SENT
        } catch (e: AdbPairingRequiredException) {
            if (retryableOpen(e, searchesUsed, tcpipSent)) OpenAttempt.TRY_ANOTHER_PORT else throw e
        } catch (e: Exception) {
            if (retryableOpen(e, searchesUsed, tcpipSent)) {
                OpenAttempt.TRY_ANOTHER_PORT
            } else {
                Diag.warn(TAG, "Could not open the ADB port over the wireless connection", e)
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

    private fun retryableOpen(e: Exception, searchesUsed: Int, commandSent: Boolean): Boolean {
        val kind = classifyConnectFailure(e)
        val decision =
            decideAfterConnectFailure(
                wireless = true,
                commandSent = commandSent,
                failure = kind,
                searchesUsed = searchesUsed,
            )
        if (decision != PortRetryDecision.SEARCH_AGAIN) return false
        Diag.warn(TAG, "Connection to the wireless port failed ($kind); asking for a fresh one")
        return true
    }

    /**
     * The latest announced wireless port not in [exclude] (latest, so a replaced port is not handed out), or null
     * within [timeoutMs]. Without [hunt] a search is made and ended for this call. A failed search is null: every
     * caller can carry on without one.
     */
    // fresh() rethrows whatever ended the hunt, and every failure means the same here.
    @Suppress("TooGenericExceptionCaught")
    suspend fun freshWirelessPort(context: Context, exclude: Set<Int>, timeoutMs: Long, hunt: WirelessPortHunt?): Int? {
        val search = hunt ?: WirelessPortHunt(context, requesting = false)
        return try {
            search.fresh(exclude, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.warn(TAG, "The search for a wireless port ended: ${e.message}")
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

    private fun pairingRequired(e: Exception): AdbPairingRequiredException {
        // One line, not a stack trace: this is expected and the UI turns it into the pairing flow.
        Diag.warn(TAG, "TLS handshake rejected, pairing required " + e.message?.replace('\n', ' '))
        return AdbPairingRequiredException(e.message, e)
    }

    private const val CONNECT_ATTEMPTS = 5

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

    /** Retrying cannot make the device trust our key, and only hides the reason behind a dead-socket error. */
    private fun Throwable.isWorthRetrying(): Boolean =
        this is Exception && this !is SocketTimeoutException && this !is AdbPairingRequiredException
}

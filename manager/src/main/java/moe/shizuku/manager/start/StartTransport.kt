package moe.shizuku.manager.start

import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbEndpoint
import moe.shizuku.manager.adb.AdbStarter
import moe.shizuku.manager.adb.Port
import moe.shizuku.manager.utils.DebugSwitchState

/** The wireless (TLS) port needs mDNS and so a network; the TCP port kept by TCP mode needs none. Decided together. */
object StartTransport {

    fun wifiRequired(tcpPort: Int, tcpMode: Boolean, overLoopback: Boolean = false): Boolean =
        !overLoopback && (tcpPort <= 0 || !tcpMode)

    /**
     * Keeps [wifiRequired]'s promise. On Android 17 adbd refuses its wireless server without a wireless network ("Not
     * enabling adbwifi."), so the port is the only way. [portListening]: `service.adb.tcp.port` outlives adbd (#71).
     */
    fun tcpPortInUse(
        usbMethod: Boolean,
        tlsSupported: Boolean,
        tcpPort: Int,
        tcpMode: Boolean,
        portListening: Boolean,
    ): Boolean = usbMethod || !tlsSupported || (tcpMode && tcpPortFallback(tcpPort) != null && portListening)

    fun tcpPortFallback(tcpPort: Int): Port? = Port.of(tcpPort)

    /** What only the user can do before a wireless port is there. */
    internal enum class UserTurn {
        NONE,

        /** Android turns wireless debugging off again without it, so this comes before the switch. */
        CONNECT_WIFI,
        TURN_ON_SWITCH,
    }

    internal fun userTurn(written: SettingWrite?, switch: DebugSwitchState, hasNetwork: Boolean): UserTurn =
        when {
            written != REFUSED || switch == ON -> NONE
            hasNetwork -> TURN_ON_SWITCH
            else -> CONNECT_WIFI
        }

    /**
     * The TCP port to go on with where a search found nothing. Not where the user has to do something: nothing answered
     * at the port before the search, and its refusal would hide what there is to do.
     */
    internal fun portAfterSearch(turn: UserTurn, tcpPort: Port?): Port? = tcpPort.takeIf { turn == NONE }

    /** [asksUser] is whether the user is asked to turn wireless debugging on for as long as nothing is found. */
    data class WirelessSearch(val limitMs: Long, val asksUser: Boolean)

    /** A start with USB searches as well, for a wireless port to open the TCP port over. */
    internal fun wirelessSearch(
        method: ShizukuSettings.StartMethod,
        turn: UserTurn,
        beforeUnlock: Boolean,
    ): WirelessSearch =
        when {
            turn == TURN_ON_SWITCH && !beforeUnlock -> WirelessSearch(SWITCH_BY_HAND_MS_MAX, asksUser = true)
            method == USB -> WirelessSearch(AdbStarter.FRESH_PORT_TIMEOUT_MS, asksUser = false)
            beforeUnlock -> WirelessSearch(LOCKED_DISCOVERY_TIMEOUT_MS, asksUser = false)
            // Nothing comes before the user connects, so they are told soon.
            turn == CONNECT_WIFI -> WirelessSearch(AdbStarter.FRESH_PORT_TIMEOUT_MS, asksUser = false)
            method == LOOPBACK -> WirelessSearch(LOOPBACK_DISCOVERY_TIMEOUT_MS, asksUser = false)
            else -> WirelessSearch(DISCOVERY_TIMEOUT_MS, asksUser = false)
        }

    /**
     * Whether a USB start opens its TCP port over wireless debugging first. `service.adb.tcp.port` outlives adbd: where
     * Android did not take the USB switch either, nothing brings adbd back on a port that does not answer.
     */
    fun opensPortOverWireless(tcpPort: Port?, isListening: Boolean, tookUsbSwitch: Boolean): Boolean =
        tcpPort == null || !(isListening || tookUsbSwitch)

    /** Whether a USB start has no port to go on with, and no network to open one over. A TV has a wired one. */
    internal fun usbStartNeedsWifi(tcpPort: Port?, isWifiConnected: Boolean, isTelevision: Boolean): Boolean =
        tcpPort == null && !isWifiConnected && !isTelevision

    /** Whether a start over [method] later on, maybe away from Wi-Fi, can only work with it. */
    internal fun nextStartNeedsWifi(
        method: ShizukuSettings.StartMethod,
        tcpPort: Int,
        tcpMode: Boolean,
        isTelevision: Boolean,
    ): Boolean =
        when (method) {
            WIRELESS,
            LOOPBACK -> !isTelevision && wifiRequired(tcpPort, tcpMode, overLoopback = method == LOOPBACK)
            USB -> usbStartNeedsWifi(Port.of(tcpPort), isWifiConnected = false, isTelevision)
            ROOT -> false
        }

    /**
     * Whether wireless debugging has to stay on for the server that was just started: Loopback searches by it, and
     * adbd, which the server dies with, runs while one of the two switches is on, over whichever port it came.
     */
    internal fun needsWirelessOn(viaTcp: Boolean, overLoopback: Boolean, isUsbDebuggingOn: () -> Boolean?): Boolean =
        !viaTcp || overLoopback || !keepsAdbdUp(isUsbDebuggingOn())

    enum class PortSource(val label: String) {
        TCP_PORT_PROPERTY("TCP port property"),
        TLS_PROPERTY("service.adb.tls.port"),
        REMEMBERED("remembered from the last start"),
        APP_SETTING("TCP port setting"),
        MDNS("mDNS"),
        SCAN("scan of the phone's own ports"),
    }

    data class PortCandidate(val endpoint: AdbEndpoint, val source: PortSource) {
        val port: Int
            get() = endpoint.port.value
    }

    sealed interface RememberedPort {
        data class Usable(val endpoint: AdbEndpoint) : RememberedPort

        data object None : RememberedPort

        data object OtherBoot : RememberedPort

        data object UnknownBoot : RememberedPort
    }

    /**
     * A wireless port is random per boot, so one from another (or an unknown, -1) boot is stale; judged by boot, not by
     * probing, since anything may listen there now. A TCP port stays a candidate, and stays a TCP port.
     */
    fun rememberedPortVerdict(
        lastPort: Int,
        lastWasClassic: Boolean,
        lastBoot: Int,
        currentBoot: Int,
        appTcpPort: Int,
    ): RememberedPort {
        val port = Port.of(lastPort) ?: return None
        return when {
            lastWasClassic || lastPort == appTcpPort -> RememberedPort.Usable(AdbEndpoint.ClassicTcp(port))
            lastBoot <= 0 || currentBoot <= 0 -> UnknownBoot
            lastBoot != currentBoot -> OtherBoot
            else -> RememberedPort.Usable(AdbEndpoint.WirelessDebugging(port))
        }
    }

    /**
     * In order: TCP property, TLS property (cleared with adbd), [remembered], the app's port; valid ports only, each
     * once, under the first that names it.
     */
    fun candidatePorts(
        configured: Int,
        tlsProperty: Int,
        remembered: AdbEndpoint?,
        appTcpPort: Int,
    ): List<PortCandidate> =
        listOfNotNull(
                Port.of(configured)?.let { PortCandidate(AdbEndpoint.ClassicTcp(it), TCP_PORT_PROPERTY) },
                Port.of(tlsProperty)?.let { PortCandidate(AdbEndpoint.WirelessDebugging(it), TLS_PROPERTY) },
                remembered?.let { PortCandidate(it, REMEMBERED) },
                Port.of(appTcpPort)?.let { PortCandidate(AdbEndpoint.ClassicTcp(it), APP_SETTING) },
            )
            .distinctBy { it.port }

    private const val DISCOVERY_TIMEOUT_MS = 15_000L

    /** Longer than Loopback's request window, so the request and the interface see it through. */
    private const val LOOPBACK_DISCOVERY_TIMEOUT_MS = 130_000L

    /** An estimate: before the unlock a long search is more likely stuck on the lock than about to succeed. */
    private const val LOCKED_DISCOVERY_TIMEOUT_MS = 30_000L

    /** For the user to turn wireless debugging on. WorkManager ends a worker after ten minutes. */
    private const val SWITCH_BY_HAND_MS_MAX = 5 * 60_000L

    /** The longest that one start takes: its longest search, and a minute for all that comes before and after. */
    const val START_MS_MAX = SWITCH_BY_HAND_MS_MAX + 60_000L
}

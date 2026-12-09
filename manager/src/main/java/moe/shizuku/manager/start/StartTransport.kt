package moe.shizuku.manager.start

import moe.shizuku.manager.adb.AdbEndpoint
import moe.shizuku.manager.adb.Port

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

    enum class PortSource(val label: String) {
        TCP_PORT_PROPERTY("TCP port property"),
        TLS_PROPERTY("service.adb.tls.port"),
        REMEMBERED("remembered from the last start"),
        APP_SETTING("TCP port setting"),
        MDNS("mDNS"),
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
        val port = Port.of(lastPort) ?: return RememberedPort.None
        return when {
            lastWasClassic || lastPort == appTcpPort -> RememberedPort.Usable(AdbEndpoint.ClassicTcp(port))
            lastBoot <= 0 || currentBoot <= 0 -> RememberedPort.UnknownBoot
            lastBoot != currentBoot -> RememberedPort.OtherBoot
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
                Port.of(configured)?.let { PortCandidate(AdbEndpoint.ClassicTcp(it), PortSource.TCP_PORT_PROPERTY) },
                Port.of(tlsProperty)?.let { PortCandidate(AdbEndpoint.WirelessDebugging(it), PortSource.TLS_PROPERTY) },
                remembered?.let { PortCandidate(it, PortSource.REMEMBERED) },
                Port.of(appTcpPort)?.let { PortCandidate(AdbEndpoint.ClassicTcp(it), PortSource.APP_SETTING) },
            )
            .distinctBy { it.port }
}

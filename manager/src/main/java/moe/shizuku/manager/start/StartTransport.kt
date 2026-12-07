package moe.shizuku.manager.start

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

    fun tcpPortFallback(tcpPort: Int): Int? = tcpPort.takeIf { it > 0 }

    enum class PortSource(val label: String) {
        TCP_PORT_PROPERTY("TCP port property"),
        TLS_PROPERTY("service.adb.tls.port"),
        REMEMBERED("remembered from the last start"),
        APP_SETTING("TCP port setting"),
        MDNS("mDNS"),
    }

    data class PortCandidate(val port: Int, val source: PortSource)

    enum class RememberedPort {
        USABLE,
        NONE,
        OTHER_BOOT,
        UNKNOWN_BOOT,
    }

    /**
     * A wireless port is random per boot, so one from another (or an unknown, -1) boot is stale; judged by boot, not by
     * probing, since anything may listen there now. A TCP port stays a candidate.
     */
    fun rememberedPortVerdict(
        lastPort: Int,
        lastWasClassic: Boolean,
        lastBoot: Int,
        currentBoot: Int,
        appTcpPort: Int,
    ): RememberedPort =
        when {
            lastPort <= 0 -> RememberedPort.NONE
            lastWasClassic || lastPort == appTcpPort -> RememberedPort.USABLE
            lastBoot <= 0 || currentBoot <= 0 -> RememberedPort.UNKNOWN_BOOT
            lastBoot != currentBoot -> RememberedPort.OTHER_BOOT
            else -> RememberedPort.USABLE
        }

    /**
     * In order: TCP property, TLS property (cleared with adbd), [remembered], the app's port; positive, deduplicated.
     */
    fun candidatePorts(
        configured: Int,
        tlsProperty: Int,
        remembered: Int?,
        appTcpPort: Int,
    ): List<PortCandidate> =
        listOf(
                PortCandidate(configured, PortSource.TCP_PORT_PROPERTY),
                PortCandidate(tlsProperty, PortSource.TLS_PROPERTY),
                PortCandidate(remembered ?: -1, PortSource.REMEMBERED),
                PortCandidate(appTcpPort, PortSource.APP_SETTING),
            )
            .filter { it.port > 0 }
            .distinctBy { it.port }
}

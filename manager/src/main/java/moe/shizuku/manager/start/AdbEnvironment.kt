package moe.shizuku.manager.start

import moe.shizuku.manager.start.StartConfigPolicy.ServerKind

/**
 * The phone's ADB world as one value: the switches and facts the platform decides adbd's life from, and the server that
 * lives in adbd's tree. Whether adbd runs and whether the TCP port listens are derived, so the model cannot disagree
 * with itself.
 *
 * The rules are Android's (AdbService and AdbDebuggingManager) as measured on the reference phone:
 * - adbd runs while USB debugging is on or the wireless debugging setting reads 1: on secure builds AdbService starts
 *   adbd for the setting before AdbDebuggingManager decides whether to serve it;
 * - adbd listens on the TCP port for as long as it runs, once a port was opened this boot;
 * - closing the TCP port (`adb usb`) restarts adbd;
 * - a server that came through ADB dies when adbd stops or restarts;
 * - Developer options' own flag, written directly as this app does, leaves both debugging settings as they are (only
 *   the Settings app's switch clears them, and it does that itself).
 */
data class AdbEnvironment(
    val usbDebugging: Boolean,
    /** The wireless debugging setting as Android holds it, which can read 1 while Android refuses to serve it. */
    val wirelessDebugging: Boolean,
    val tcpPort: TcpPort,
    val server: ServerKind,
) {
    /** The TCP port adbd listens on while it runs: set by a `tcpip` request, cleared by a reboot. */
    sealed interface TcpPort {
        data object Unset : TcpPort

        data class Set(val port: Int) : TcpPort {
            init {
                require(port in 1..MAX_PORT) { "port $port" }
            }
        }

        companion object {
            /** The port from a property that reads a number, 0 or -1 for none. */
            fun of(port: Int): TcpPort = if (port in 1..MAX_PORT) Set(port) else Unset
        }
    }

    /** Something an event takes away, which is what a warning has to say. */
    sealed interface Loss {
        data object ShizukuStops : Loss

        data class TcpPortCloses(val port: Int) : Loss
    }

    sealed interface Event {
        data class DeveloperOptions(val on: Boolean) : Event

        /** The TCP port closed on request, which restarts adbd. */
        data object TcpPortClosed : Event

        data class UsbDebugging(val on: Boolean) : Event

        data class WirelessDebugging(val on: Boolean) : Event
    }

    val adbdRuns: Boolean
        get() = usbDebugging || wirelessDebugging

    /** The port adbd answers on, or null when it does not listen on one. */
    val tcpPortListening: TcpPort.Set?
        get() = (tcpPort as? TcpPort.Set)?.takeIf { adbdRuns }

    /** The environment after [event], with its consequence applied: a server that came through ADB dies with adbd. */
    fun after(event: Event): AdbEnvironment {
        val next =
            when (event) {
                is Event.DeveloperOptions -> this
                Event.TcpPortClosed -> copy(tcpPort = TcpPort.Unset)
                is Event.UsbDebugging -> copy(usbDebugging = event.on)
                is Event.WirelessDebugging -> copy(wirelessDebugging = event.on)
            }
        val adbdStops = !next.adbdRuns || (event == Event.TcpPortClosed && adbdRuns)
        return if (next.server.dependsOnAdbd && adbdStops) next.copy(server = ServerKind.NOT_RUNNING) else next
    }

    /**
     * What [event] would take away, read off the environment before and after it. Closing the port is not a loss of the
     * event that asks for exactly that.
     */
    fun lossesFrom(event: Event): List<Loss> {
        val next = after(event)
        return listOfNotNull(
            Loss.ShizukuStops.takeIf { server != ServerKind.NOT_RUNNING && next.server == ServerKind.NOT_RUNNING },
            tcpPortListening
                ?.takeIf { next.tcpPortListening == null && event != Event.TcpPortClosed }
                ?.let { Loss.TcpPortCloses(it.port) },
        )
    }

    private companion object {
        const val MAX_PORT = 65_535
    }
}

package moe.shizuku.manager.adb

/** A TCP port number, 1..65535; the only way in is [of]. */
@JvmInline
value class Port private constructor(val value: Int) {
    companion object {
        private val RANGE = 1..65_535

        fun of(value: Int): Port? = if (value in RANGE) Port(value) else null
    }
}

/**
 * Where a connection to adbd goes, and what kind of port it is. The kind is decided where the port is chosen and
 * decides what the handshake accepts (see [handshakeStep]): the client never guesses it.
 */
sealed interface AdbEndpoint {
    val port: Port

    /** Found through mDNS, the TLS port property or the remembered wireless port: it must start TLS. */
    data class WirelessDebugging(override val port: Port) : AdbEndpoint

    /** The TCP mode port, from adbd's property or the user's setting: the only kind that may ask to sign a token. */
    data class ClassicTcp(override val port: Port) : AdbEndpoint
}

val AdbEndpoint.isWirelessDebugging: Boolean
    get() =
        when (this) {
            is AdbEndpoint.WirelessDebugging -> true
            is AdbEndpoint.ClassicTcp -> false
        }

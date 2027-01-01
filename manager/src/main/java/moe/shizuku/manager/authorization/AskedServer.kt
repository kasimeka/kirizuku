package moe.shizuku.manager.authorization

import moe.shizuku.manager.start.liveServerKind
import rikka.shizuku.Shizuku
import rikka.shizuku.server.PowerLevel

/**
 * The server that a question to the user was about, and what it can do. The answer is for this one only: another that
 * comes while the question is open may run as root.
 */
internal data class AskedServer(private val server: Any?, val level: PowerLevel) {
    fun isStill(now: Any?): Boolean = server != null && server == now

    fun isStillThere(): Boolean = isStill(Shizuku.binder)

    companion object {
        /** Blocking. */
        fun now(): AskedServer {
            // First: of a server that comes in between, the level is not held to be this one's.
            val server = Shizuku.binder
            return AskedServer(server, if (liveServerKind() == ROOT) PowerLevel.ROOT else PowerLevel.ADB)
        }
    }
}

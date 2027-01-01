package moe.shizuku.manager.ext.server

import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.manifest.ServerEvent
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.utils.ShizukuStateMachine.State

/** A server that is there. [identity] tells it from the ones before it; null when it could not be asked. */
internal data class LiveServer(val uid: Int, val sdk: Int, val identity: String?)

/** What an extension is told, but for the server: asking it takes a while, and is done only when somebody listens. */
internal data class ServerChange(
    val event: ServerEvent,
    val previous: State,
    val byUser: Boolean,
    val willRestart: Boolean,
)

/**
 * What a change of state is to an extension; null when it is nothing, as for a server that outlives the closing of
 * adbd's port, or one that is being replaced.
 */
internal fun serverEvent(from: State, to: State): ServerEvent? =
    when (to) {
        STARTING -> if (from == STOPPED || from == CRASHED) ServerEvent.STARTING else null
        RUNNING -> if (from == RUNNING || from == PORT_CLOSING) null else ServerEvent.STARTED
        STOPPING -> ServerEvent.STOPPING
        CALLED_OFF,
        EXITING,
        SENT_AWAY,
        PORT_CLOSING -> null
        STOPPED ->
            when (from) {
                STARTING,
                CALLED_OFF -> ServerEvent.START_FAILED
                STOPPING,
                EXITING,
                SENT_AWAY,
                PORT_CLOSING -> ServerEvent.STOPPED
                RUNNING,
                STOPPED,
                CRASHED -> null
            }
        CRASHED -> ServerEvent.CRASHED
    }

internal val ServerEvent.hasServer: Boolean
    get() = this == ServerEvent.STARTED || this == ServerEvent.STOPPING

/** What an extension was told last. [server] is the identity of the one that had started. */
internal data class Heard(val event: ServerEvent, val server: String?) {
    fun stored(): String = listOfNotNull(event.wire, server).joinToString(" ")

    companion object {
        fun of(stored: String): Heard? {
            val event = ServerEvent.of(stored.substringBefore(' ')) ?: return null
            return Heard(event, stored.substringAfter(' ', "").ifEmpty { null })
        }
    }
}

/** Not a start that it knows of, because the same server is found again when only this app restarted. */
internal fun isNews(event: ServerEvent, server: String?, heard: Heard?): Boolean =
    event != ServerEvent.STARTED || heard?.event != ServerEvent.STARTED || server == null || heard.server != server

/** What an extension missed while this app was not running, of which only the end counts. */
internal fun missed(now: State, heard: Heard?): ServerChange? =
    when (now) {
        RUNNING -> ServerChange(ServerEvent.STARTED, heard.state(), byUser = false, willRestart = false)
        STOPPED ->
            when (heard?.event) {
                ServerEvent.STARTING,
                ServerEvent.STARTED,
                ServerEvent.STOPPING ->
                    ServerChange(ServerEvent.STOPPED, heard.state(), byUser = false, willRestart = false)
                ServerEvent.START_FAILED,
                ServerEvent.STOPPED,
                ServerEvent.CRASHED,
                null -> null
            }
        // These are on their way to a state that is told by itself.
        STARTING,
        CALLED_OFF,
        STOPPING,
        EXITING,
        SENT_AWAY,
        PORT_CLOSING,
        CRASHED -> null
    }

private fun Heard?.state(): State = this?.event?.state ?: STOPPED

private val ServerEvent.state: State
    get() =
        when (this) {
            ServerEvent.STARTING -> STARTING
            ServerEvent.STARTED -> RUNNING
            ServerEvent.STOPPING -> STOPPING
            ServerEvent.START_FAILED,
            ServerEvent.STOPPED -> STOPPED
            ServerEvent.CRASHED -> CRASHED
        }

private val State.wire: String
    get() =
        when (this) {
            STARTING,
            CALLED_OFF -> "starting"
            RUNNING -> "running"
            STOPPING,
            EXITING,
            SENT_AWAY,
            PORT_CLOSING -> "stopping"
            STOPPED -> "stopped"
            CRASHED -> "crashed"
        }

internal fun ServerChange.lua(server: LiveServer?): LuaValue =
    record(
        "event" to event.wire.lua(),
        "state" to event.state.wire.lua(),
        "previous" to previous.wire.lua(),
        "can_use_shizuku" to event.hasServer.lua(),
        "by_user" to byUser.lua(),
        "will_restart" to willRestart.lua(),
        "uid" to server?.uid?.lua(),
        "sdk" to server?.sdk?.lua(),
    )

package moe.shizuku.manager.utils

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import moe.shizuku.manager.stop.StopMark
import moe.shizuku.manager.utils.ShizukuStateMachine.State

/** What the state machine is told. Whoever tells it says what happened, never which state to be in. */
internal sealed interface ServerInput {
    data class StartBegan(val byUser: Boolean) : ServerInput

    /** @param isAlive whether a server answers all the same, such as the one that was to be replaced. */
    data class StartFailed(val isAlive: Boolean) : ServerInput

    data object BinderArrived : ServerInput

    data object BinderDied : ServerInput

    data class StopAsked(val byUser: Boolean) : ServerInput

    /** The server was told to exit. */
    data object ExitSent : ServerInput

    /** The kirizuku of another user sent the server away, which is about to exit. */
    data object StoppedElsewhere : ServerInput

    /** adbd is about to restart on another port, which some servers outlive. */
    data object PortClosing : ServerInput

    data class PortClosed(val isAlive: Boolean) : ServerInput

    /** Somebody looked. */
    data class Polled(val isAlive: Boolean) : ServerInput
}

/**
 * @param byUser whether the user asked for the start or the stop that led here.
 * @param calledOffAtMs when a start was called off that a server may still come of. Kept apart from the state: the
 *   server that was to be replaced may answer, stop and die before the new one arrives.
 */
internal data class ServerMoment(
    val state: State,
    val sinceMs: Long,
    val byUser: Boolean,
    val calledOffAtMs: Long? = null,
) {
    fun after(input: ServerInput, nowMs: Long): ServerMoment {
        val calledOff = calledOffAtMs?.takeIf { nowMs - it < STARTING_GRACE_MS && input !is ServerInput.StartBegan }
        val reached = state.after(input, ageMs = nowMs - sinceMs)
        val isUnwanted =
            calledOff != null && reached == RUNNING && (state in SERVERLESS || input == ServerInput.BinderArrived)
        val next = if (isUnwanted) STOPPING else reached
        val isAskedByUser =
            when (input) {
                is ServerInput.StartBegan -> input.byUser
                is ServerInput.StopAsked if next != state -> input.byUser
                else -> if (next == state || state in ASKED_FOR) byUser else false
            }
        return ServerMoment(
            next,
            if (next == state) sinceMs else nowMs,
            isAskedByUser,
            if (state == STARTING && next == CALLED_OFF) nowMs else calledOff,
        )
    }
}

/** Matches `Starter.waitForBinder`, so a poll does not contradict a start still being waited on. */
internal const val STARTING_GRACE_MS = 60_000L

/** Covers the wait for extensions and the server's exit; a server that answers after it did not stop. */
internal const val LEAVING_GRACE_MS = 10_000L

private val SERVERLESS = setOf(State.STOPPED, State.CRASHED)

/**
 * Whether a stop asked for in this kirizuku is over, and the debugging switches may go off: also that of a start that
 * no server came of, which may have turned them on.
 */
internal fun stopsHere(from: State, to: State): Boolean =
    to == State.STOPPED &&
        when (from) {
            CALLED_OFF,
            STOPPING,
            EXITING,
            PORT_CLOSING -> true
            SENT_AWAY,
            STARTING,
            RUNNING,
            STOPPED,
            CRASHED -> false
        }

/** What automation apps are told of a change; null for nothing. */
internal enum class AnnouncedStatus(val wire: Int) {
    STOPPED(0),
    RUNNING(1),
}

/** The server ends this process before it exits after Harakiri, so that is said as it is sent away. */
internal fun State.announced(from: State, mark: StopMark): AnnouncedStatus? =
    when (this) {
        RUNNING -> AnnouncedStatus.RUNNING
        STOPPED,
        CRASHED -> if (from == EXITING && mark == StopMark.HARAKIRI) null else AnnouncedStatus.STOPPED
        EXITING -> if (mark == StopMark.HARAKIRI) AnnouncedStatus.STOPPED else null
        STARTING,
        CALLED_OFF,
        STOPPING,
        SENT_AWAY,
        PORT_CLOSING -> null
    }

private val ASKED_FOR = setOf(State.STARTING, State.CALLED_OFF, State.STOPPING, State.EXITING)

internal fun State.after(input: ServerInput, ageMs: Long): State =
    when (input) {
        is ServerInput.StartBegan -> STARTING
        is ServerInput.StartFailed ->
            when {
                this == CALLED_OFF -> if (input.isAlive) STOPPING else STOPPED
                this != STARTING -> polled(input.isAlive, ageMs)
                input.isAlive -> RUNNING
                else -> STOPPED
            }
        ServerInput.BinderArrived ->
            when (this) {
                CALLED_OFF,
                STOPPING -> STOPPING
                SENT_AWAY -> SENT_AWAY
                else -> RUNNING
            }
        ServerInput.BinderDied ->
            when (this) {
                RUNNING -> CRASHED
                STOPPING,
                EXITING,
                SENT_AWAY,
                PORT_CLOSING -> STOPPED
                STARTING,
                CALLED_OFF,
                STOPPED,
                CRASHED -> this
            }
        is ServerInput.StopAsked ->
            when (this) {
                RUNNING,
                PORT_CLOSING -> STOPPING
                STARTING -> CALLED_OFF
                CALLED_OFF,
                STOPPING,
                EXITING,
                SENT_AWAY,
                STOPPED,
                CRASHED -> this
            }
        ServerInput.ExitSent -> if (this == STOPPING) EXITING else this
        ServerInput.StoppedElsewhere ->
            when (this) {
                RUNNING,
                STOPPING -> SENT_AWAY
                STARTING -> CALLED_OFF
                CALLED_OFF,
                EXITING,
                SENT_AWAY,
                PORT_CLOSING,
                STOPPED,
                CRASHED -> this
            }
        ServerInput.PortClosing -> if (this == RUNNING) PORT_CLOSING else this
        is ServerInput.PortClosed ->
            if (this == PORT_CLOSING) (if (input.isAlive) RUNNING else STOPPED) else polled(input.isAlive, ageMs)
        is ServerInput.Polled -> polled(input.isAlive, ageMs)
    }

/**
 * A failed look says nothing about a start that is still booting, and an answer nothing about a server that was just
 * told to stop. Both only for a while, so that a start or a stop that nobody ends cannot hold the state for ever.
 */
private fun State.polled(isAlive: Boolean, ageMs: Long): State =
    when (this) {
        STARTING ->
            when {
                isAlive -> RUNNING
                ageMs < STARTING_GRACE_MS -> this
                else -> STOPPED
            }
        CALLED_OFF ->
            when {
                isAlive -> STOPPING
                ageMs < STARTING_GRACE_MS -> this
                else -> STOPPED
            }
        STOPPING,
        EXITING,
        SENT_AWAY,
        PORT_CLOSING ->
            when {
                !isAlive -> STOPPED
                ageMs < LEAVING_GRACE_MS -> this
                else -> RUNNING
            }
        RUNNING -> if (isAlive) this else CRASHED
        STOPPED,
        CRASHED -> if (isAlive) RUNNING else STOPPED
    }

/** With [ranBefore], the server that ran at first has to go before another counts as come. */
internal suspend fun Flow<State>.awaitServer(ranBefore: Boolean) {
    val _ = dropWhile { ranBefore && it == RUNNING }.first { it == RUNNING }
}

/** A server that was told to go turns the debugging switches off as it does, which would hit a start beside it. */
internal suspend fun Flow<State>.awaitLeft() {
    val _ = first { it !in LEAVING }
}

private val LEAVING = setOf(State.EXITING, State.SENT_AWAY, State.PORT_CLOSING)

/** Whatever fails, every listener hears [state]. [redraw] comes first, as a listener may end this process. */
internal fun tellEveryone(
    state: ShizukuStateMachine.State,
    redraw: () -> Unit,
    listeners: Iterable<(ShizukuStateMachine.State) -> Unit>,
    onFailure: (Throwable) -> Unit,
) {
    runCatching(redraw).onFailure(onFailure)
    listeners.forEach { listener -> runCatching { listener(state) }.onFailure(onFailure) }
}

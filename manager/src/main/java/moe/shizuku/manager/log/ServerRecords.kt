package moe.shizuku.manager.log

import kirizuku.log.BinderTrigger
import kirizuku.log.ExitWhy
import kirizuku.log.Handover
import kirizuku.log.Recipient
import kirizuku.log.ServerOutcome
import kirizuku.log.ServerWhat
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The server's records, which it writes to its spool with kirizuku-api's log slice and this store collects. The
 * enums are that slice's own; the fields here must match what it writes, which ServerRecordsTest checks against the
 * schema file.
 */

/** The server's start, from its main until it handed the binder to kirizuku and the apps. */
@Serializable
@SerialName("server")
data class ServerStart(
    val manager: PackageName? = null,
    val servicesWaitMs: Long? = null,
    val users: Int? = null,
    val packages: Int? = null,
    val listedWhileLocked: Boolean? = null,
    val clientsHanded: Int? = null,
    val clientsNotHanded: Int? = null,
    val outcome: ServerOutcome,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(outcome.failed)

    override fun readable() =
        describe(
            outcome.text,
            "apps handed the binder" to clientsHanded,
            "apps not handed it" to clientsNotHanded,
            "error" to error?.value,
        )
}

/** One hand-over of the server's binder to an app. */
@Serializable
@SerialName("server_binder")
data class ServerBinder(
    val app: PackageName,
    val user: Int,
    val to: Recipient,
    val trigger: BinderTrigger,
    val attempt: Int,
    val result: Handover,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(result.failed)

    override fun readable() =
        describe(
            "${app.value} ${result.text}",
            "user" to user,
            "when" to trigger.name.lowercase(),
            "attempt" to attempt.takeIf { it > 1 },
            "error" to error?.value,
        )
}

@Serializable
@SerialName("server_event")
data class ServerEvent(
    val what: ServerWhat,
    val app: PackageName? = null,
    val uid: Int? = null,
    val user: Int? = null,
    val count: Int? = null,
    val exitCode: Int? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() =
        describe(
            what.text,
            "app" to app?.value,
            "uid" to uid,
            "user" to user,
            "count" to count,
            "exit code" to exitCode,
            "error" to error?.value,
        )
}

/** How the server ended; a server killed from outside writes none. */
@Serializable
@SerialName("server_exit")
data class ServerExit(
    val why: ExitWhy,
    val service: String? = null,
    /** `class.method:line`, innermost first. */
    val frames: List<String>? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(why.failed)

    override fun readable() =
        describe(why.text, "service" to service, "at" to frames?.firstOrNull(), "error" to error?.value)
}

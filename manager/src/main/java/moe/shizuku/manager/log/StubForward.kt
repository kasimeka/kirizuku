package moe.shizuku.manager.log

import kirizuku.log.StubOutcome
import kirizuku.log.StubVia
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The stub app's record, which it writes to logcat only with kirizuku-api's log slice. The enums are that slice's own;
 * the fields here must match what it writes, which ServerRecordsTest checks against the schema file.
 */

/** One request the stub app passed on to the hidden kirizuku, or could not. */
@Serializable
@SerialName("stub_forward")
data class StubForward(
    val via: StubVia,
    val action: String? = null,
    val outcome: StubOutcome,
    val target: PackageName? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(outcome.failed)

    override fun readable() = describe(outcome.text, "to" to target?.value, "error" to error?.value)
}

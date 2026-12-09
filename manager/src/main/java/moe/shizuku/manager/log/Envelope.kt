package moe.shizuku.manager.log

import kotlinx.serialization.Serializable

/** The fields every record carries, filled in by the logger: a call site only adds what its own work knows. */
@Serializable
internal data class Envelope(
    val schema: Int,
    val id: RecordId,
    val parentId: RecordId? = null,
    val level: Level,
    val timeMs: Long,
    val uptimeMs: Long? = null,
    val durationMs: Long? = null,
    val bootCount: Int? = null,
    val process: Process,
    val pid: Int? = null,
    val appVersionName: String? = null,
    val appVersionCode: Long? = null,
    val apiLevel: Int? = null,
    val abi: String? = null,
    val device: String? = null,
    val buildFingerprint: String? = null,
    val userUnlocked: Boolean? = null,
    /** Fields whose values looked like a secret and were left out. */
    val refused: List<String>? = null,
    /** Fields cut, or left out, to keep a native record within its fixed size. */
    val truncated: List<String>? = null,
    /** Present only on a record sent to logcat after the time it was made, which [timeMs] still says. */
    val mirroredLate: Boolean? = null,
    /** In the store and its export only: whether logcat has the record yet. */
    val logcat: Mirror? = null,
)

enum class Mirror {
    PENDING,
    DONE,
}

/** What this process knows about itself, read once. */
internal data class Environment(
    val pid: Int,
    val bootCount: Int?,
    val appVersionName: String,
    val appVersionCode: Long,
    val apiLevel: Int,
    val abi: String,
    val device: String,
    val buildFingerprint: String,
)

internal const val SCHEMA_VERSION = 1

/** A record's moment and links, as the logger saw them when it was written. */
internal data class Stamp(
    val id: RecordId,
    val parent: RecordId?,
    val timeMs: Long,
    val uptimeMs: Long,
    val userUnlocked: Boolean,
    val durationMs: Long?,
)

internal fun envelope(environment: Environment, stamp: Stamp, level: Level): Envelope =
    Envelope(
        schema = SCHEMA_VERSION,
        id = stamp.id,
        parentId = stamp.parent,
        level = level,
        timeMs = stamp.timeMs,
        uptimeMs = stamp.uptimeMs,
        durationMs = stamp.durationMs,
        bootCount = environment.bootCount,
        process = APP,
        pid = environment.pid,
        appVersionName = environment.appVersionName,
        appVersionCode = environment.appVersionCode,
        apiLevel = environment.apiLevel,
        abi = environment.abi,
        device = environment.device,
        buildFingerprint = environment.buildFingerprint,
        userUnlocked = stamp.userUnlocked,
    )

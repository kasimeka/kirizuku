package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The native starter's record, which it writes to its own spool (manager/src/main/rust/starter) and this store
 * collects. The fields here must match what it writes: its host tests check every record against the schema file this
 * type generates.
 */

enum class StarterOutcome(override val text: String, override val failed: Boolean) : Happening {
    STARTED("the starter started the server", false),
    FAILED("the starter failed", true),
}

/** The starter's exit codes by name; the forked child's (`set_classpath`, `app_process`) reach the app as its watch. */
enum class StarterExit {
    SUCCESS,
    SELF_PATH,
    SET_CLASSPATH,
    FORK,
    APP_PROCESS,
    WRONG_UID,
    APK_PATH,
    DROP,
}

/** One run of the native starter, from its arguments to how the new server's first seconds went. */
@Serializable
@SerialName("starter_run")
data class StarterRun(
    val uid: Int? = null,
    /** Whether root started the server without root's powers. */
    val dropped: Boolean? = null,
    /** Whether KernelSU, where there is one, keeps that server from becoming root again. */
    val ksuNoEscape: Boolean? = null,
    val oldServersFound: Int? = null,
    val oldServersKilled: Int? = null,
    val oldServersUnkillable: Int? = null,
    val serverPid: Int? = null,
    val execAttempts: Int? = null,
    val serverWatch: ServerWatch? = null,
    val serverExitCode: Int? = null,
    val serverSignal: Int? = null,
    val watchedMs: Int? = null,
    val outcome: StarterOutcome,
    /** Absent when the run ended in a panic, which [error] then places. */
    val exitCode: StarterExit? = null,
    /** The failing call and its errno's name, such as `access: ENOENT`. */
    val error: String? = null,
    @SerialName("package") val app: PackageName? = null,
    val apkPath: String? = null,
    /** Where the plain starter log went. */
    val stdoutLog: String? = null,
) : Record {
    override val level
        get() = level(outcome.failed)

    override fun readable() =
        describe(
            outcome,
            "exit" to exitCode?.name?.lowercase(),
            "server" to serverWatch?.name?.lowercase(),
            "exit code" to serverExitCode,
            "signal" to serverSignal,
            "after ms" to watchedMs,
            "old servers killed" to oldServersKilled?.takeIf { it > 0 },
            "error" to error,
        )
}

/** A spool kirizuku collects through its server, with the bound its read takes and the file its cursor lives in. */
internal enum class Spooled(val path: String, val maxBytes: Int, val cursorFile: String) {
    SERVER(kirizuku.log.Spool.SERVER_PATH, kirizuku.log.Spool.MAX_BYTES, "log.collected"),

    /** The native starter's, beside the server's; its bound is the starter's own (shell.rs). */
    STARTER("/data/user_de/0/com.android.shell/kirizuku-starter.jsonl", 64 * 1024, "log.collected.starter"),
}

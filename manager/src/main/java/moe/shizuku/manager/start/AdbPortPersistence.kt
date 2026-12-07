package moe.shizuku.manager.start

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.shell.ShellSession
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.ShizukuStateMachine

/**
 * `persist.adb.tcp.port` survives reboots (`service.adb.tcp.port` does not), so a boot start is a plain connection to
 * 127.0.0.1. It is in adbd's SELinux context: the shell's `setprop` fails on enforcing devices (stock Samsung) and
 * works on permissive ones (FYT 7870 head unit). [reconcile] writes it unasked where the hotspot cannot start the
 * server. The port is open to any network the device joins.
 */
object AdbPortPersistence {

    private const val KEY = "persist.adb.tcp.port"

    private val operations = Mutex()

    enum class Outcome {
        APPLIED,
        REFUSED,

        /** Nothing is remembered about the build: a later start may succeed. */
        UNKNOWN,
        UNAVAILABLE,
    }

    private fun wantedPort(enable: Boolean): Int = if (enable) ShizukuSettings.getTcpPort() else 0

    private suspend fun applyLocked(enable: Boolean): Outcome =
        withContext(Dispatchers.IO) {
            val port = wantedPort(enable)
            if (!ShizukuStateMachine.isRunning()) return@withContext Outcome.UNAVAILABLE

            val output = StringBuilder()
            val session = ShellSession()
            val code =
                runCatching {
                        session.run("setprop $KEY $port") { line -> output.append(line.text) }
                    }
                    .getOrElse { throwable ->
                        Log.w(AppConstants.TAG, "Could not run the write to $KEY", throwable)
                        return@withContext Outcome.UNKNOWN
                    }

            val readBack = read()
            val outcome = writeOutcome(code, readBack, port)
            when (outcome) {
                Outcome.APPLIED -> Log.i(AppConstants.TAG, "$KEY is $port; the port will outlive a reboot")

                Outcome.REFUSED ->
                    Log.w(
                        AppConstants.TAG,
                        "$KEY was refused (exit $code, reads back ${readBack ?: "nothing"}): " +
                            output.toString().trim(),
                    )

                else -> Log.w(AppConstants.TAG, "Could not confirm $KEY (exit $code): the property is unreadable")
            }
            outcome
        }

    /** The write and its preferences as one transaction, under [reconcile]'s mutex. */
    suspend fun setByUser(enable: Boolean): Outcome = operations.withLock {
        // Cancellable while waiting for the lock; once held, the write and preferences finish together.
        withContext(NonCancellable) {
            val outcome = applyLocked(enable)
            val applied = outcome == Outcome.APPLIED
            ShizukuSettings.setPersistAdbPort(if (enable) applied else !applied)
            if (applied) {
                // The fallback neither takes back a port the user switched on nor restores one switched off.
                ShizukuSettings.setPersistAdbPortAuto(false)
                ShizukuSettings.setPersistAdbPortDeclined(!enable)
            }
            outcome
        }
    }

    private suspend fun read(): Int? =
        withContext(Dispatchers.IO) {
            if (!ShizukuStateMachine.isRunning()) return@withContext null

            val printed = StringBuilder()
            runCatching {
                    ShellSession().run("getprop $KEY") { line ->
                        if (line.text.isNotBlank()) printed.append(line.text.trim())
                    }
                }
                .getOrNull()

            printed.toString().trim().toIntOrNull()
        }

    @Volatile private var selinuxNotEnforcedCache: Boolean? = null

    /** An app may read selinuxfs only where the policy is not enforced, so the refused read itself answers false. */
    fun selinuxNotEnforced(): Boolean =
        selinuxNotEnforcedCache
            ?: runCatching {
                    File("/sys/fs/selinux/enforce").readText().trim() == "0"
                }
                .getOrDefault(false)
                .also { selinuxNotEnforcedCache = it }

    /** Loopback rests on the TCP port where the hotspot takes Wi-Fi down, or where SELinux lets the port persist. */
    fun needsTcpPortFallback(context: Context): Boolean =
        tcpPortFallback(ClientWifi.hotspotDisplacesClient(context), selinuxNotEnforced())

    /** After a start, off the main thread. Only ever touches a port the fallback wrote itself. */
    suspend fun reconcile(context: Context, @ShizukuSettings.StartMethod method: Int) {
        // As with the user's toggle: the wait is cancellable, the transaction is not.
        operations.withLock {
            withContext(NonCancellable) { reconcileLocked(context, method) }
        }
    }

    private suspend fun reconcileLocked(context: Context, method: Int) {
        val overLoopback = method == ShizukuSettings.StartMethod.LOOPBACK
        val tcpMode = ShizukuSettings.getTcpMode()

        if (shouldClearAutoPort(ShizukuSettings.getPersistAdbPortAuto(), overLoopback, tcpMode)) {
            clearAutoPort()
        } else {
            persistIfNeeded(
                PortFallbackFacts(
                    overLoopback = overLoopback,
                    tcpMode = tcpMode,
                    fallbackDevice = needsTcpPortFallback(context),
                    declined = ShizukuSettings.getPersistAdbPortDeclined(),
                    refusedOnThisBuild = ShizukuSettings.getPersistAdbPortRefusedBuild() == Build.FINGERPRINT,
                    wanted = ShizukuSettings.getTcpPort(),
                )
            )
        }
    }

    private suspend fun clearAutoPort() {
        when (applyLocked(false)) {
            Outcome.APPLIED -> {
                ShizukuSettings.setPersistAdbPort(false)
                ShizukuSettings.setPersistAdbPortAuto(false)
                Diag.info(AppConstants.TAG, "The start no longer needs the ADB port after a reboot; $KEY is cleared")
            }

            else -> Diag.warn(AppConstants.TAG, "Could not clear $KEY the fallback wrote")
        }
    }

    private suspend fun persistIfNeeded(facts: PortFallbackFacts) {
        // Without a shell command on devices the fallback is not for.
        if (!shouldAutoPersistPort(facts, current = null)) return

        val current = read()
        when {
            current == facts.wanted -> {
                if (!ShizukuSettings.getPersistAdbPort()) {
                    ShizukuSettings.setPersistAdbPort(true)
                    ShizukuSettings.setPersistAdbPortAuto(true)
                }
            }
            shouldAutoPersistPort(facts, current) -> writeAutoPort(facts.wanted)
        }
    }

    private suspend fun writeAutoPort(wanted: Int) {
        // A port the user switched on stays theirs even when this moves it.
        val userOwned = ShizukuSettings.getPersistAdbPort() && !ShizukuSettings.getPersistAdbPortAuto()
        when (applyLocked(true)) {
            Outcome.APPLIED -> {
                ShizukuSettings.setPersistAdbPort(true)
                if (!userOwned) ShizukuSettings.setPersistAdbPortAuto(true)
                Diag.info(
                    AppConstants.TAG,
                    "Start without Wi-Fi: the TCP port $wanted stays open after a reboot, " +
                        "so this device starts without a network",
                )
            }

            Outcome.REFUSED -> {
                ShizukuSettings.setPersistAdbPortRefusedBuild(Build.FINGERPRINT)
                Diag.info(
                    AppConstants.TAG,
                    "Start without Wi-Fi: the platform refused $KEY; this build will not be asked " +
                        "again, and a start here needs Wi-Fi",
                )
            }

            Outcome.UNKNOWN ->
                Diag.warn(AppConstants.TAG, "Start without Wi-Fi: could not confirm $KEY; a later start will try again")

            Outcome.UNAVAILABLE -> Unit
        }
    }
}

/**
 * A refused `setprop` and an unreadable property both read back empty, so [exitCode] (-1 when not run) tells them apart
 * (#285).
 */
internal fun writeOutcome(exitCode: Int, readBack: Int?, port: Int): AdbPortPersistence.Outcome =
    when {
        readBack == port -> AdbPortPersistence.Outcome.APPLIED
        exitCode > 0 || readBack != null -> AdbPortPersistence.Outcome.REFUSED
        else -> AdbPortPersistence.Outcome.UNKNOWN
    }

/** See [AdbPortPersistence.needsTcpPortFallback]; an unknown hotspot answer counts as no. */
internal fun tcpPortFallback(hotspotDisplacesClient: Boolean?, selinuxNotEnforced: Boolean): Boolean =
    hotspotDisplacesClient == true || selinuxNotEnforced

internal data class PortFallbackFacts(
    val overLoopback: Boolean,
    val tcpMode: Boolean,
    val fallbackDevice: Boolean,
    val declined: Boolean,
    val refusedOnThisBuild: Boolean,
    val wanted: Int,
)

/**
 * [current] is null on the cheap first pass, before the shell is asked. TCP mode is required: without it every start
 * closes the port.
 */
internal fun shouldAutoPersistPort(facts: PortFallbackFacts, current: Int?): Boolean =
    with(facts) {
        overLoopback && tcpMode && fallbackDevice && !declined && !refusedOnThisBuild && wanted > 0 && current != wanted
    }

internal fun shouldClearAutoPort(autoApplied: Boolean, overLoopback: Boolean, tcpMode: Boolean): Boolean =
    autoApplied && (!overLoopback || !tcpMode)

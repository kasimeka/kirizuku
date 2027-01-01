package moe.shizuku.manager.start

import android.content.Context
import android.os.Build
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.Port
import moe.shizuku.manager.log.AdbPortEvent
import moe.shizuku.manager.log.AdbPortWhat
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.shell.ShellSession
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

            val session = ShellSession()
            val code =
                runCatching { session.run("setprop $KEY $port") {} }
                    .getOrElse { throwable ->
                        Log.event(AdbPortEvent(WRITE_DID_NOT_RUN, port, error = ErrorClass.of(throwable)))
                        return@withContext Outcome.UNKNOWN
                    }

            val readBack = read()
            val outcome = writeOutcome(code, readBack, port)
            val what =
                when (outcome) {
                    Outcome.APPLIED -> AdbPortWhat.APPLIED
                    Outcome.REFUSED -> AdbPortWhat.REFUSED
                    Outcome.UNKNOWN,
                    Outcome.UNAVAILABLE -> AdbPortWhat.UNCONFIRMED
                }
            Log.event(AdbPortEvent(what, port, exitCode = code))
            outcome
        }

    /** The write and its preferences as one transaction, under [reconcile]'s mutex. */
    suspend fun setByUser(enable: Boolean): Outcome = operations.withLock {
        // Cancellable while waiting for the lock; once held, the write and preferences finish together.
        withContext(NonCancellable) {
            val outcome = applyLocked(enable)
            val applied = outcome == APPLIED
            ShizukuSettings.setPersistAdbPort(if (enable) applied else !applied)
            if (applied) {
                // The fallback neither takes back a port the user switched on nor restores one switched off.
                ShizukuSettings.setPersistAdbPortAuto(false)
                ShizukuSettings.setPersistAdbPortDeclined(!enable)
                NetworkHold.endIfStartNeedsWifi(ShizukuApplication.appContext)
            }
            outcome
        }
    }

    private suspend fun read(): Int? =
        withContext(Dispatchers.IO) {
            if (!ShizukuStateMachine.isRunning()) return@withContext null

            val printed = StringBuilder()
            val _ = runCatching {
                ShellSession().run("getprop $KEY") { line ->
                    if (line.text.isNotBlank()) printed.append(line.text.trim())
                }
            }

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
    suspend fun reconcile(context: Context, method: ShizukuSettings.StartMethod) {
        // As with the user's toggle: the wait is cancellable, the transaction is not.
        operations.withLock {
            withContext(NonCancellable) { reconcileLocked(context, method) }
        }
    }

    private suspend fun reconcileLocked(context: Context, method: ShizukuSettings.StartMethod) {
        val overLoopback = method == LOOPBACK
        val tcpMode = ShizukuSettings.getTcpMode()

        if (shouldClearAutoPort(ShizukuSettings.getPersistAdbPortAuto(), overLoopback, tcpMode)) {
            clearAutoPort()
        } else {
            persistIfNeeded(
                PortFallbackFacts(
                    overLoopback = startedOverLoopback(method, liveServerKind()),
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
            APPLIED -> {
                ShizukuSettings.setPersistAdbPort(false)
                ShizukuSettings.setPersistAdbPortAuto(false)
                Log.event(AdbPortEvent(CLEARED))
                NetworkHold.endIfStartNeedsWifi(ShizukuApplication.appContext)
            }

            else -> Log.event(AdbPortEvent(CLEAR_FAILED))
        }
    }

    private suspend fun persistIfNeeded(facts: PortFallbackFacts) {
        // Without a shell command on devices the fallback is not for.
        if (!shouldAutoPersistPort(facts, current = null)) return

        val current = read()
        if (
            shouldAutoPersistPort(facts, current) &&
                mayWritePort(current?.let(Port::of), ShizukuSettings.getPersistAdbPort())
        ) {
            writeAutoPort(facts.wanted)
        }
    }

    private suspend fun writeAutoPort(wanted: Int) {
        // A port the user switched on stays theirs even when this moves it.
        val userOwned = ShizukuSettings.getPersistAdbPort() && !ShizukuSettings.getPersistAdbPortAuto()
        when (applyLocked(true)) {
            APPLIED -> {
                ShizukuSettings.setPersistAdbPort(true)
                if (!userOwned) ShizukuSettings.setPersistAdbPortAuto(true)
                Log.event(AdbPortEvent(FALLBACK_KEPT, wanted))
            }

            REFUSED -> {
                ShizukuSettings.setPersistAdbPortRefusedBuild(Build.FINGERPRINT)
                Log.event(AdbPortEvent(FALLBACK_REFUSED, wanted))
            }

            UNKNOWN -> Log.event(AdbPortEvent(FALLBACK_UNCONFIRMED, wanted))

            UNAVAILABLE -> Unit
        }
    }
}

/**
 * A refused `setprop` and an unreadable property both read back empty, so [exitCode] (-1 when not run) tells them apart
 * (#285).
 */
internal fun writeOutcome(exitCode: Int, readBack: Int?, port: Int): AdbPortPersistence.Outcome =
    when {
        readBack == port -> APPLIED
        exitCode > 0 || readBack != null -> REFUSED
        else -> UNKNOWN
    }

/** See [AdbPortPersistence.needsTcpPortFallback]; an unknown hotspot answer counts as no. */
internal fun tcpPortFallback(hotspotDisplacesClient: Boolean?, selinuxNotEnforced: Boolean): Boolean =
    hotspotDisplacesClient == true || selinuxNotEnforced

/**
 * A start with Root leaves the port alone, whatever the method in Settings: root could write it where the shell may
 * not.
 */
internal fun startedOverLoopback(method: ShizukuSettings.StartMethod, server: StartConfigPolicy.ServerKind): Boolean =
    method == LOOPBACK && server == ADB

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

/**
 * A port set outside kirizuku is somebody else's: the fallback writes over an unset (or unreadable) property, or one
 * kirizuku wrote ([written]), never adopting another's value as its own, since it would later clear it.
 */
internal fun mayWritePort(current: Port?, written: Boolean): Boolean = current == null || written

internal fun shouldClearAutoPort(autoApplied: Boolean, overLoopback: Boolean, tcpMode: Boolean): Boolean =
    autoApplied && (!overLoopback || !tcpMode)

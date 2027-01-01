package moe.shizuku.manager.start

import android.content.Context
import android.os.IBinder
import android.os.SystemClock
import androidx.annotation.StringRes
import java.net.InetSocketAddress
import java.net.Socket
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.RootGrants
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.PowerControl
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import moe.shizuku.manager.utils.EnvironmentUtils
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuManager
import rikka.shizuku.server.ServerPower

/**
 * How the watchdog brings back a server that was this: one that root started must not have debugging switched on for
 * it.
 */
fun ServerKind.comesBackWith(default: ShizukuSettings.StartMethod): ShizukuSettings.StartMethod =
    when (this) {
        ROOT,
        ROOT_DROPPED -> ShizukuSettings.StartMethod.ROOT
        ADB,
        NOT_RUNNING -> default
    }

/**
 * What is believed of a server that says it is this. Any process of the shell's can hand one over that claims root, and
 * end it for kirizuku to come back with root.
 */
internal fun ServerKind.believed(isFromRoot: Boolean, startedWithRoot: Boolean): ServerKind =
    when (this) {
        ROOT -> if (isFromRoot) this else ADB
        // Its own uid is the shell's, so only the start tells.
        ROOT_DROPPED -> if (startedWithRoot) this else ADB
        ADB,
        NOT_RUNNING -> this
    }

/** The method of a start that names none. */
internal fun StartTrigger.method(
    last: ServerKind,
    inSettings: ShizukuSettings.StartMethod,
): ShizukuSettings.StartMethod = if (bringsBack) last.comesBackWith(inSettings) else inSettings

/** What runs now, asked of the server itself rather than of any record of how it was started. */
fun liveServerKind(): ServerKind {
    val binder = Shizuku.binder?.takeIf { it.pingBinder() } ?: return NOT_RUNNING
    val known = lastAsked?.takeIf { it.first == binder }?.second
    val power = known ?: AuthorizationManager.accessState()?.power?.also { lastAsked = binder to it }
    return StartConfigPolicy.serverKind(power ?: unsaidPower(RootGrants.hasRootServer()))
}

/** One that does not say is of a version from before root, unless root handed it over and it only failed to answer. */
internal fun unsaidPower(hasRootServer: Boolean): ServerPower = if (hasRootServer) ServerPower.ROOT else ServerPower.ADB

/** The server that was asked last and its answer, which holds for as long as it runs. */
@Volatile private var lastAsked: Pair<IBinder, ServerPower>? = null

/**
 * The ADB environment as the phone has it now, but for the two switches, which Android may hide. Wi-Fi counts as
 * connected only while the radio reads enabled as well: a restart runs the moment Wi-Fi is switched off, while the
 * connection still reads as up and the radio already reads disabling.
 */
fun Context.liveAdbEnvironment(usbDebugging: Boolean, wirelessDebugging: Boolean): AdbEnvironment =
    AdbEnvironment(
        usbDebugging = usbDebugging,
        wirelessDebugging = wirelessDebugging,
        tcpPort = AdbEnvironment.TcpPort.of(EnvironmentUtils.getAdbTcpPort()),
        server = liveServerKind(),
    )

/** With a switch that Android hides taken for on. For the main thread, where nobody else can be asked. */
fun Context.assumedAdbEnvironment(): AdbEnvironment =
    liveAdbEnvironment(
        EnvironmentUtils.usbDebuggingState().mayBeOn,
        EnvironmentUtils.wirelessDebuggingState().mayBeOn,
    )

/** With the server asked about a switch that Android hides. Blocking. */
fun Context.askedAdbEnvironment(): AdbEnvironment =
    liveAdbEnvironment(
        keepsAdbdUp(CoreSwitch.USB_DEBUGGING.isOn()),
        keepsAdbdUp(CoreSwitch.WIRELESS_DEBUGGING.isOn()),
    )

/** A switch that nobody could read is not one to rely on. */
internal fun keepsAdbdUp(isOn: Boolean?): Boolean = isOn == true

/**
 * Asks a server that runs as root to leave, for one of the shell's to take its place: the shell cannot end it, and
 * there is never more than one. Blocks for as long as that takes; whether no such server is left.
 */
internal fun endRootServer(): Boolean {
    val old = Shizuku.binder ?: return true
    if (liveServerKind() != ROOT) return true
    PowerControl.restoreUnderRoot()
    // It may be gone before it answers.
    val _ = runCatching { ShizukuManager.exit() }
    val until = SystemClock.elapsedRealtime() + ROOT_SERVER_LEAVES_MS_MAX
    while (old.pingBinder() && SystemClock.elapsedRealtime() < until) Thread.sleep(ROOT_SERVER_POLL_MS)
    return !old.pingBinder()
}

private const val ROOT_SERVER_LEAVES_MS_MAX = 3_000L
private const val ROOT_SERVER_POLL_MS = 50L

/** "adb" or "root"; null when nothing runs. */
@StringRes
fun ServerKind.labelRes(): Int? =
    when (this) {
        NOT_RUNNING -> null
        ADB -> R.string.transport_adb
        ROOT -> R.string.transport_root
        ROOT_DROPPED -> R.string.transport_root_dropped
    }

/** What the running server is, or null when nothing runs. */
fun Context.runningAsLabel(): String? = liveServerKind().labelRes()?.let(::getString)

/** The same, ready to append to a notification: " · adb", or nothing when nothing runs. */
fun Context.runningAsSuffix(): String = runningAsLabel()?.let { " · $it" } ?: ""

/**
 * The ADB transports adbd offers right now: the TCP port if something answers on it (the property outlives adbd, so it
 * is asked, not read), and wireless debugging if its server is up or its switch reads on. Blocks for a local connect,
 * so not on the main thread.
 */
fun Context.liveAdbTransports(): String {
    val port = EnvironmentUtils.getAdbTcpPort()
    val classic =
        port > 0 &&
            runCatching {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), PORT_PROBE_TIMEOUT_MS) }
                }
                .isSuccess
    val wireless = EnvironmentUtils.getAdbTlsPort() > 0 || EnvironmentUtils.wirelessDebuggingState() == ON
    return listOfNotNull(
            getString(R.string.transport_classic_port, port).takeIf { classic },
            getString(R.string.transport_wireless).takeIf { wireless },
        )
        .joinToString(" + ")
        .ifEmpty { getString(R.string.transport_adb) }
}

private const val PORT_PROBE_TIMEOUT_MS = 250

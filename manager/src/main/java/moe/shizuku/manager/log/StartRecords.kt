package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class StartMethod {
    WIRELESS,
    USB,
    LOOPBACK,
    ROOT,
}

/** Who asked for a start. */
enum class StartTrigger(
    /** Somebody asked for the start, if not with a tap in the app. */
    val isUsers: Boolean = false,
    /** For a server that went, and so with what it ran as: one of root's must not have debugging switched on for it. */
    val bringsBack: Boolean = false,
    /** Comes once, for what could not be done before the unlock: a root that was refused there is asked for again. */
    val followsUnlock: Boolean = false,
) {
    UNSPECIFIED,
    APPS_SCREEN,
    BINDER_REQUEST(bringsBack = true),
    BOOT,
    HIDING_WATCH(bringsBack = true),
    HOME_RESTART,
    HOME_START,
    HOME_METHOD,
    LOCKED_BOOT,
    LOCKED_START_FAILED(followsUnlock = true),
    LOCKED_START_STALLED(followsUnlock = true),
    MANUAL_START(isUsers = true),
    NOTIFICATION_RETRY,
    /** Only in logs of older versions. */
    OPEN_TCP_PORT,
    PACKAGE_REPLACED(bringsBack = true),
    PAIRING_ACCESSIBILITY(isUsers = true),
    SECOND_CONNECT,
    SETTINGS,
    SETUP_LOOPBACK,
    SETUP_ROOT,
    SETUP_WIRELESS,
    START_ACTIONS,
    SWITCH,
    USER_UNLOCKED(followsUnlock = true),
    WADB_INTENT,
    WATCHDOG_DIRECT(bringsBack = true),
    WATCHDOG_FALLBACK(bringsBack = true),
    WATCHDOG_NOTIFICATION(bringsBack = true),
    WATCHDOG_RESTART(bringsBack = true),
}

enum class RequestDecision {
    IGNORED_RUNNING,
    STAYS_STOPPED,
    ROOT_NOT_GIVEN,
    JOINED_IN_FLIGHT,
    DEFERRED_UNTIL_UNLOCK,
    STARTED,
    STARTED_BEFORE_UNLOCK,
}

enum class RequestHandling(val failed: Boolean = false) {
    QUEUED,
    QUEUED_WAITING_FOR_WIFI,
    QUEUE_FAILED(failed = true),
    WIFI_REQUIRED(failed = true),
    BEFORE_UNLOCK_SERVICE,
    BEFORE_UNLOCK_SERVICE_REFUSED(failed = true),
    LEFT_FOR_UNLOCK_NEEDS_WIFI,
    REPLACING_START_BEFORE_UNLOCK,
}

/** A request for a start: what asked, and what became of the request. The start itself is a [Start] under it. */
@Serializable
@SerialName("start_request")
data class StartRequest(
    val trigger: StartTrigger,
    val method: StartMethod,
    val forced: Boolean,
    val userInitiated: Boolean,
    val replacesInFlight: Boolean,
    val afterCancellingStartBeforeUnlock: Boolean = false,
    var decision: RequestDecision? = null,
    var inFlightAgeMs: Long? = null,
    var handling: RequestHandling? = null,
    override var error: ErrorClass? = null,
) : Work {
    override val level
        get() = level(error != null || handling?.failed == true)

    override fun readable() =
        describe(
            "start asked for by ${trigger.name.lowercase()}",
            "decision" to decision?.name?.lowercase(),
            "then" to handling?.name?.lowercase(),
            "error" to error?.value,
        )
}

/** What a start switched along the way. */
enum class Switched {
    TCP_MODE_ON,
    USB_DEBUGGING_ON,
    ADB_KEY_KEPT,
    WIRELESS_DEBUGGING_BOUNCED,
    TCP_PORT_CLOSED,
    TCP_PORT_OPENED,
    ADBD_SWITCHED_TO_TCP,
    WIRELESS_DEBUGGING_OFF_AFTER,
    WIRELESS_DEBUGGING_OFF_AFTER_FAILED,
}

enum class LoopbackState {
    AWAITING_ADBD,
    VERIFYING_ADBD,
    ADBD_READY,
    ADBD_LOST,
}

enum class Hotspot {
    UP,
    REFUSED,
    DID_NOT_COME_UP,
    NO_WIFI_SERVICE,
    AVOIDED_IT_DISPLACES_WIFI,
    GIVEN_UP_IT_DISPLACED_WIFI,
}

enum class HotspotRefusal {
    NO_CHANNEL,
    GENERIC,
    INCOMPATIBLE_MODE,
    TETHERING_DISALLOWED,
    UNKNOWN,
    NO_ANSWER,
    THREW,
}

enum class ConnectFailure {
    REFUSED_OR_CLOSED,
    TLS,
    PAIRING,
    OTHER,
}

enum class AdbTransport {
    TCP,
    TLS,
}

enum class ServerWatch {
    RUNNING,
    EXITED,
    SIGNALLED,
}

enum class StarterFatal {
    WRONG_UID,
    DROP,
    PIPE,
    FORK,
    APP_PROCESS,
    APK_PATH,
    OTHER,
}

enum class TcpPortOpen {
    OPENED,
    NOT_LISTENING_AFTER,
    NO_WIFI_TO_BORROW,
    NO_WIRELESS_PORT,
    FAILED,
}

enum class StartOutcome(val failed: Boolean = false) {
    STARTED,
    DEFERRED_FOR_HIDING,
    ALREADY_RUNNING,
    SKIPPED_OTHER_START_UNDER_WAY,
    FAILED(failed = true),
    FAILED_WILL_RETRY(failed = true),
    CANCELLED,
}

enum class StartFailure {
    PAIRING_REQUIRED,
    TIMED_OUT,
    ADBD_LOST,
    NOT_AUTHORISED,
    CONNECTION_LOST,
    USB_WITHOUT_PORT,
    NO_WIRELESS_PORT,
    WIRELESS_DEBUGGING_OFF,
    ROOT_NOT_THERE,
    ROOT_GONE,
    ROOT_REFUSED,
    ROOT_UNANSWERED,
    ROOT_CANNOT_DROP,
    ROOT_STARTER,
    ROOT_SERVER_STAYS,
    OTHER,
}

/**
 * One attempt to start the server, over ADB or with root, from the choice of port to the outcome: the ports tried and
 * what became of each, the Loopback search's states, what was switched, what the starter reported, and how it ended.
 */
@Serializable
@SerialName("start")
data class Start(
    val method: StartMethod,
    val trigger: StartTrigger,
    val beforeUnlock: Boolean = false,
    var attempt: Int? = null,
    val switched: Flags<Switched> = Flags(),
    var hotspotDisplacesWifi: Boolean? = null,
    var selinuxEnforced: Boolean? = null,
    var tcpPortFallback: Boolean? = null,
    var tcpPortProperty: Int? = null,
    var tlsPortProperty: Int? = null,
    val ports: PortTrail = PortTrail(),
    var searches: Int = 0,
    var adbdLostRounds: Int = 0,
    val loopback: Seq<LoopbackState> = Seq(LOOPBACK_STATES),
    var hotspot: Hotspot? = null,
    var hotspotRefusal: HotspotRefusal? = null,
    var hotspotAttempts: Int = 0,
    var hotspotError: ErrorClass? = null,
    var foregroundError: ErrorClass? = null,
    var searchError: ErrorClass? = null,
    var wirelessPasses: Int = 0,
    var wirelessWrites: Int = 0,
    var wirelessWriteFailed: Boolean = false,
    var wifiWaitAsks: Int? = null,
    var tcpPortWanted: Int? = null,
    var tcpPortReadBack: Int? = null,
    var tcpPortOpen: TcpPortOpen? = null,
    var tcpPortOpenError: ErrorClass? = null,
    var connectFailure: ConnectFailure? = null,
    var port: Int? = null,
    var transport: AdbTransport? = null,
    var oldServersFound: Int = 0,
    var oldServersKilled: Int = 0,
    var oldServersUnkillable: Int = 0,
    var serverPid: Int? = null,
    var serverWatch: ServerWatch? = null,
    var serverExitCode: Int? = null,
    var serverSignal: Int? = null,
    var watchedMs: Int? = null,
    var starterFatal: StarterFatal? = null,
    /** What the program that gives root ended with, for a start with Root. */
    var suExitCode: Int? = null,
    var starterWarnings: Int = 0,
    var starterLogWritable: Boolean? = null,
    var adbdPid: Int? = null,
    var previousServerRanS: Long? = null,
    var adbdRestarted: Boolean? = null,
    var outcome: StartOutcome? = null,
    var failure: StartFailure? = null,
    override var error: ErrorClass? = null,
) : LongWork {
    override val kind
        get() = WorkKind.START

    override val level
        get() = level(error != null || outcome?.failed == true)

    override fun cancelled() {
        outcome = CANCELLED
    }

    override fun readable() =
        describe(
            "${method.name.lowercase()} start by ${trigger.name.lowercase()}: ${outcome?.name?.lowercase() ?: "no outcome"}",
            "port" to port,
            "why" to failure?.name?.lowercase(),
            "ports tried" to ports.size.takeIf { it > 0 },
            "server" to serverWatch?.name?.lowercase(),
            "error" to error?.value,
        )

    companion object {
        /** The search passes through at most a handful of states per attempt. */
        const val LOOPBACK_STATES = 12
    }
}

@Serializable
@SerialName("tcp_port_close")
data class TcpPortClose(val port: Int, val outcome: TcpPortCloseOutcome, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(outcome.failed)

    override fun readable() = describe(outcome, "port" to port, "error" to error?.value)
}

enum class TcpPortCloseOutcome(override val text: String, override val failed: Boolean = false) : Happening {
    CLOSED("the ADB TCP port was closed"),
    NOT_LISTENING("the ADB TCP port was not open"),
    KEY_STORE("the ADB TCP port could not be closed: the ADB key is unreadable", failed = true),
    FAILED("the ADB TCP port could not be closed", failed = true),
}

/** Putting the Wi-Fi client back after the hotspot a start raised. */
@Serializable
@SerialName("client_wifi")
data class ClientWifiEvent(val what: ClientWifiWhat) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = what.text
}

enum class ClientWifiWhat(override val text: String, override val failed: Boolean = false) : Happening {
    HOTSPOT_CLOSE_FAILED("the local-only hotspot could not be closed", failed = true),
    ON_AFTER_HOTSPOT("Wi-Fi is on after the hotspot"),
    LEFT_OFF("Wi-Fi was switched off after the hotspot, so it stays off"),
    ON_THROUGH_SERVICE("Wi-Fi did not come back after the hotspot, so it was switched on through the Wi-Fi service"),
    ON_THROUGH_SHELL("Wi-Fi did not come back after the hotspot, so it was switched on through the shell"),
    SHELL_FAILED("Wi-Fi did not come back after the hotspot, and the shell could not switch it on", failed = true),
    NO_SHELL("Wi-Fi did not come back after the hotspot, and there is no shell to switch it on with", failed = true),
}

/** `persist.adb.tcp.port`, which keeps the ADB TCP port open across a reboot. */
@Serializable
@SerialName("adb_port")
data class AdbPortEvent(
    val what: AdbPortWhat,
    val port: Int? = null,
    val exitCode: Int? = null,
    val error: ErrorClass? = null,
) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "port" to port, "exit" to exitCode, "error" to error?.value)
}

enum class AdbPortWhat(override val text: String, override val failed: Boolean = false) : Happening {
    WRITE_DID_NOT_RUN("the port property could not be written", failed = true),
    APPLIED("the ADB TCP port will outlive a reboot"),
    REFUSED("the platform refused the port property", failed = true),
    UNCONFIRMED("the port property could not be read back", failed = true),
    CLEARED("the start no longer needs the port after a reboot, so the property is cleared"),
    CLEAR_FAILED("the port property the fallback wrote could not be cleared", failed = true),
    FALLBACK_KEPT("start without Wi-Fi: the TCP port stays open after a reboot"),
    FALLBACK_REFUSED("start without Wi-Fi: the platform refused the port property, so a start here needs Wi-Fi"),
    FALLBACK_UNCONFIRMED("start without Wi-Fi: the port property could not be confirmed, so a later start tries again"),
    RECONCILE_FAILED("the ADB port could not be settled after a start", failed = true),
}

/** The ADB client's own failures that are not one start's: mDNS, the key store, a connection closing. */
@Serializable
@SerialName("adb")
data class AdbEvent(val what: AdbWhat, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error?.value)
}

enum class AdbWhat(override val text: String, override val failed: Boolean = false) : Happening {
    MDNS_START_FAILED("an mDNS search could not start", failed = true),
    MDNS_STOP_FAILED("an mDNS search could not stop", failed = true),
    MDNS_RESOLVE_FAILED("an mDNS service could not be resolved", failed = true),
    CLOSE_FAILED("an ADB connection could not be closed", failed = true),
    KEY_STORE_UNAVAILABLE("AndroidKeyStore cannot make the ADB key's encryption key", failed = true),
    PAIRING_HEADER_INVALID("a pairing packet had an invalid header", failed = true),
    PEER_INFO_TOO_LARGE("the pairing peer's information was too large", failed = true),
}

enum class EndpointKind {
    WIRELESS_DEBUGGING,
    CLASSIC_TCP,
}

/** An ADB port that answered the way its kind never does, refused before anything was signed. */
@Serializable
@SerialName("adb_refused")
data class AdbRefused(val port: Int, val endpoint: EndpointKind, val refusal: AdbRefusal) : Record {
    override val level
        get() = level(refusal.failed)

    override fun readable() = describe(refusal, "port" to port, "kind" to endpoint.name.lowercase())
}

enum class AdbRefusal(override val text: String, override val failed: Boolean = true) : Happening {
    AUTH_ON_WIRELESS(
        "a port posing as wireless debugging asked to be signed in with kirizuku's key, so it was refused"
    ),
    CNXN_ON_WIRELESS("a port posing as wireless debugging skipped encryption, so it was refused"),
    BAD_TOKEN("an ADB port asked kirizuku to sign something of the wrong size, so it was refused"),
    UNEXPECTED_REPLY("an ADB port answered out of turn, so it was refused"),
}

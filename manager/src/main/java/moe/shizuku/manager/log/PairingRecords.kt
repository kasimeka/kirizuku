package moe.shizuku.manager.log

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class PairingRoute {
    NOTIFICATION,
    ACCESSIBILITY,
    DIALOG,
}

enum class PairingStep {
    DIALOG_READ,
    ADDRESS_FROM_DIALOG,
    ADDRESS_DISCOVERED,
    KEY_LOADED,
    PAIRED,
    START_ASKED,
}

enum class PairingOutcome(val failed: Boolean = false) {
    PAIRED,
    NO_ENDPOINT(failed = true),
    KEY_STORE(failed = true),
    CANNOT_CONNECT(failed = true),
    WRONG_CODE(failed = true),
    FAILED(failed = true),
}

/** One pairing with wireless debugging: the route, the steps it reached and the outcome. Never the code. */
@Serializable
@SerialName("pairing")
data class Pairing(
    val route: PairingRoute,
    val steps: Flags<PairingStep> = Flags(),
    var outcome: PairingOutcome? = null,
    override var error: ErrorClass? = null,
) : Work {
    override val level
        get() = level(error != null || outcome?.failed == true)

    override fun readable() =
        describe(
            "pairing by ${route.name.lowercase()}: ${outcome?.name?.lowercase() ?: "no outcome"}",
            "steps" to steps.names(PairingStep.entries),
            "error" to error?.value,
        )
}

@Serializable
@SerialName("pairing_event")
data class PairingEvent(val what: PairingWhat, val error: ErrorClass? = null) : Record {
    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error?.value)
}

/*
 * Pairing's native record, which its natives (manager/src/main/rust/pairing) write to logcat only, in this app's process.
 * The fields here must match what they write: PairingNativeRecordsTest checks their sample against the schema file this
 * type generates.
 */

enum class PairingNativeWhat(override val text: String) : Happening {
    TOO_MANY_PAIRINGS("too many pairings were running at once"),
    PASSWORD_TOO_LONG("the pairing password was too long"),
    CONTEXT_NOT_MADE("the pairing could not be set up"),
    MESSAGE_NOT_MADE("this phone's pairing message could not be made"),
    MESSAGE_TOO_LONG("the other side's pairing message was too long"),
    MESSAGE_NOT_PROCESSED("the other side's pairing message was not accepted"),
    KEY_NOT_DERIVED("the pairing key could not be made"),
    CIPHER_NOT_MADE("the pairing's encryption could not be set up"),
    INPUT_TOO_LONG("a pairing message was too long to encrypt or decrypt"),
    NOT_ENCRYPTED("a pairing message could not be encrypted"),
    NOT_DECRYPTED("a pairing message could not be decrypted, usually because the code was wrong"),
    NOT_RUNNING("the pairing had already ended"),
    OUT_OF_ORDER("a pairing step came out of order"),
    PANICKED("pairing's native code crashed");

    override val failed
        get() = true
}

/** Something pairing's natives could not do; Java is told only that it failed. Never the code or a key. */
@Serializable
@SerialName("pairing_native")
data class PairingNativeEvent(
    val what: PairingNativeWhat,
    /** Where the panic was, such as `panic: pairing/src/natives.rs:7`; only for [PairingNativeWhat.PANICKED]. */
    val error: String? = null,
) : Record {
    init {
        require((what == PairingNativeWhat.PANICKED) == (error != null)) { "only a panic names its place" }
    }

    override val level
        get() = level(what.failed)

    override fun readable() = describe(what, "error" to error)
}

enum class PairingWhat(override val text: String, override val failed: Boolean = false) : Happening {
    ACCESSIBILITY_CONNECTED("the pairing accessibility service connected"),
    ACCESSIBILITY_CONNECTED_TV("the pairing accessibility service connected on a TV"),
    ACCESSIBILITY_UNBOUND("the pairing accessibility service was switched off"),
    ACCESSIBILITY_UNBOUND_PAIRED("the pairing accessibility service was switched off after pairing"),
    BRING_UP_FAILED("Shizuku could not be brought up for pairing", failed = true),
    NO_PAIRING_ROW("no pairing row was found in Settings", failed = true),
    FOREGROUND_REFUSED("the pairing service could not enter the foreground", failed = true),
    SERVICE_START_FAILED("the pairing service could not be started", failed = true),
}

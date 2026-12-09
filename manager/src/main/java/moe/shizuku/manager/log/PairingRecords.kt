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

package moe.shizuku.manager.adb

import java.net.ConnectException
import moe.shizuku.manager.log.PairingOutcome

/** A pairing's failure as its record carries it. */
internal fun pairingOutcomeOf(error: Throwable): PairingOutcome =
    when (error) {
        is ConnectException -> PairingOutcome.CANNOT_CONNECT
        is AdbInvalidPairingCodeException -> PairingOutcome.WRONG_CODE
        is AdbKeyException -> PairingOutcome.KEY_STORE
        else -> PairingOutcome.FAILED
    }

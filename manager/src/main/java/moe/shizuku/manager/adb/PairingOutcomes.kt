package moe.shizuku.manager.adb

import java.net.ConnectException
import moe.shizuku.manager.log.PairingOutcome

/** A pairing's failure as its record carries it. */
internal fun pairingOutcomeOf(error: Throwable): PairingOutcome =
    when (error) {
        is ConnectException -> CANNOT_CONNECT
        is AdbInvalidPairingCodeException -> WRONG_CODE
        is AdbKeyException -> KEY_STORE
        else -> FAILED
    }

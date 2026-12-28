package moe.shizuku.manager.adb

/** The most causes looked through; a chain may be a circle. */
private const val CAUSES_MAX = 8

/**
 * Whether adbd turned this device's key down, which only pairing again helps. adbd says so with a TLS alert, whose name
 * the TLS library puts into the message; a handshake cut off by adbd restarting has none.
 */
internal fun Throwable.isKeyRejection(): Boolean =
    generateSequence(this) { it.cause }
        .take(CAUSES_MAX)
        .mapNotNull { it.message }
        .any { it.contains("ALERT", ignoreCase = true) || it.contains("CERTIFICATE", ignoreCase = true) }

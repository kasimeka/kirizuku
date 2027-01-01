package moe.shizuku.manager.ext.api

import moe.shizuku.manager.start.liveServerKind

/** Whether the server runs as root now: one that dropped to shell privileges does not. */
internal fun isServerRoot(): Boolean = liveServerKind() == ROOT

/** Ends the call as `unavailable` unless the server runs as root now. */
internal fun requireRoot() {
    requireShizuku()
    if (!isServerRoot()) refuse(ApiErrorCode.UNAVAILABLE, "Shizuku does not run as root")
}

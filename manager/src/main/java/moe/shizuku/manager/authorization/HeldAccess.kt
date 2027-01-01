package moe.shizuku.manager.authorization

import kotlin.time.Duration.Companion.milliseconds

/** What a uid may do, as it was before a change of many and as Undo gives it back. */
internal sealed interface HeldAccess {
    data object None : HeldAccess

    data object Permanent : HeldAccess

    data class Until(val expiryMs: Long) : HeldAccess

    /** It could not be asked. */
    data object Unknown : HeldAccess
}

/** Blocking: a server round trip per uid. */
internal fun heldAccess(uids: List<Int>): Map<Int, HeldAccess> {
    val expiries = TemporaryGrants.expiries()
    return uids.associateWith { uid ->
        heldAccessOf(
            isAllowed = runCatching { AuthorizationManager.granted(uid) }.getOrNull(),
            expiryMs = expiries?.get(uid),
            areExpiriesKnown = expiries != null,
        )
    }
}

/** The server calls an app allowed whose time still runs, so without the expiries nobody knows for how long. */
internal fun heldAccessOf(isAllowed: Boolean?, expiryMs: Long?, areExpiriesKnown: Boolean): HeldAccess =
    when {
        expiryMs != null -> HeldAccess.Until(expiryMs)
        isAllowed == false -> HeldAccess.None
        isAllowed == null || !areExpiriesKnown -> HeldAccess.Unknown
        else -> HeldAccess.Permanent
    }

/** Those that granting, or revoking, may change. */
internal fun Map<Int, HeldAccess>.changedBy(grant: Boolean): Map<Int, HeldAccess> = filterValues {
    it != if (grant) HeldAccess.Permanent else HeldAccess.None
}

/** What Undo gives back: not what nobody knows. */
internal fun Map<Int, HeldAccess>.undone(): Map<Int, HeldAccess> = filterValues { it != HeldAccess.Unknown }

/** Blocking. Time that ran out meanwhile is not given again. */
internal fun HeldAccess.giveTo(uid: Int) {
    when (this) {
        HeldAccess.Unknown -> Unit
        HeldAccess.None -> AuthorizationManager.revoke(uid)
        HeldAccess.Permanent -> AuthorizationManager.grant(uid)
        is HeldAccess.Until -> {
            AuthorizationManager.revoke(uid)
            val left = (expiryMs - System.currentTimeMillis()).milliseconds
            if (left.isPositive()) {
                val _ = TemporaryGrants.grant(uid, GrantLifetime.Timed(left), prompt = null)
            }
        }
    }
}

/**
 * Gives back what each app had [before]. What is allowed or taken away at one level moves the other, and time at a
 * level ends with its permission for ADB: so the level that the server does not run at, [setOther], goes first.
 */
internal fun undoBatch(before: Map<Int, HeldAccess>, setOther: (Int) -> Unit, give: (Map<Int, HeldAccess>) -> Unit) {
    before.keys.forEach(setOther)
    give(before)
}

package moe.shizuku.manager.manage

/** What came of a change that Android was asked to make to an app. */
sealed interface AppChange {
    data object Done : AppChange

    /** [reason] is Android's own word for it, where it gave one. */
    data class Refused(val reason: String?) : AppChange
}

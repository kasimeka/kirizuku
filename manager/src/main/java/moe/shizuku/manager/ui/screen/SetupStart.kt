package moe.shizuku.manager.ui.screen

import moe.shizuku.manager.start.StartStatus
import moe.shizuku.manager.start.isUnderWay

/** How far the start that Setup needs has come. */
internal enum class SetupStart {
    NO_SERVER,

    /** Goes on by itself once the user has turned Wireless debugging on. */
    WAITS_FOR_USER,
    UNDER_WAY,
    SERVED;

    companion object {
        fun of(status: StartStatus, running: Boolean): SetupStart =
            when {
                status is WaitingForWirelessDebugging -> WAITS_FOR_USER
                status.isUnderWay -> UNDER_WAY
                running -> SERVED
                else -> NO_SERVER
            }
    }
}

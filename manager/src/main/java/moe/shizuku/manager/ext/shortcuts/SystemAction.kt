package moe.shizuku.manager.ext.shortcuts

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What the phone itself does with a pair of buttons. It is made to wait, not switched off: a phone claims both buttons
 * only for an action that is on, and buttons that nobody claims change the volume or lock the screen.
 */
internal enum class SystemAction(val event: ShortcutEvent, val namespace: String, val key: String) {
    /** Android's own, and what HyperOS and MIUI build on: PhoneWindowManager.getScreenshotChordLongPressDelay. */
    SCREENSHOT(ShortcutEvent.POWER_VOLUME_DOWN, "systemui", "screenshot_keychord_delay");

    sealed interface Delay {
        /** Nothing is set, and the phone uses its own. */
        data object Default : Delay

        data class Set(val ms: Long) : Delay

        companion object {
            private const val DEFAULT_WIRE = "null"

            /** As `device_config get` prints it. */
            fun parse(text: String): Delay? =
                if (text == DEFAULT_WIRE) Default else text.toLongOrNull()?.takeIf { it >= 0 }?.let(::Set)

            fun wire(delay: Delay): String =
                when (delay) {
                    Default -> DEFAULT_WIRE
                    is Set -> delay.ms.toString()
                }
        }
    }

    sealed interface Change {
        data class Wait(val before: Delay) : Change

        data class PutBack(val before: Delay) : Change

        /** Somebody else set another delay since. */
        data object Forget : Change
    }

    companion object {
        /**
         * Letting go of the buttons sooner cancels the phone's action. Holding them this long still runs it, which is
         * the way to a screenshot when the phone lost its power and nobody could put the delay back.
         */
        val WAIT = Delay.Set(ms = 3_000)

        /** Between two times that this app sets a delay: another party may take it away each time. */
        private val WAIT_PAUSE = 1.minutes

        /** Many keys can change one after another. */
        private val LOOK_PAUSE = 2.seconds

        /** How long to leave the phone alone after [changes] were made. */
        fun pauseAfter(changes: List<Change>): Duration =
            if (changes.any { it is Change.Wait }) WAIT_PAUSE else LOOK_PAUSE

        /** @param before what was set when the action was made to wait; null when it was not */
        fun change(current: Delay, before: Delay?, isTaken: Boolean): Change? =
            when {
                isTaken -> if (current == WAIT) null else Change.Wait(current)
                before == null -> null
                current == WAIT -> Change.PutBack(before)
                else -> Change.Forget
            }
    }
}

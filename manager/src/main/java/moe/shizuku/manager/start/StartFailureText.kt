package moe.shizuku.manager.start

import androidx.annotation.StringRes
import java.util.concurrent.TimeoutException
import moe.shizuku.manager.R
import moe.shizuku.manager.log.HotspotRefusal

/** The hotspot is the reason only for a search that found nothing, and only where this start was refused one. */
@StringRes
internal fun timeoutText(e: TimeoutException, refusal: HotspotRefusal?): Int =
    when (refusal.takeIf { e is NoPortException }) {
        INCOMPATIBLE_MODE -> R.string.start_failed_hotspot_incompatible
        TETHERING_DISALLOWED -> R.string.start_failed_hotspot_disallowed
        else -> R.string.start_failed_no_port
    }

/** The search for a wireless port ended with nothing. */
internal class NoPortException : TimeoutException("No wireless port was found")

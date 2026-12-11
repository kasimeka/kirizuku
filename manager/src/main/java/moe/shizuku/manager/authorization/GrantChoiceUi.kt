package moe.shizuku.manager.authorization

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.StringRes
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.milliseconds
import moe.shizuku.manager.R

private const val DEFAULT_UNTIL_OFFSET_MINUTES = 30L

@StringRes
fun TemporaryGrantPreset.labelRes(): Int =
    when (this) {
        TemporaryGrantPreset.ONE_MINUTE -> R.string.grant_duration_1_minute
        TemporaryGrantPreset.FIVE_MINUTES -> R.string.grant_duration_5_minutes
    }

fun showGrantUntilTimePicker(context: Context, onPicked: (GrantLifetime.Timed) -> Unit) {
    val initial = ZonedDateTime.now().plusMinutes(DEFAULT_UNTIL_OFFSET_MINUTES)
    TimePickerDialog(
            context,
            { _, hourOfDay, minute ->
                val nowMs = System.currentTimeMillis()
                val expiryMs = expiryAtTimeOfDay(nowMs, hourOfDay, minute)
                onPicked(GrantLifetime.Timed((expiryMs - nowMs).milliseconds))
            },
            initial.hour,
            initial.minute,
            DateFormat.is24HourFormat(context),
        )
        .show()
}

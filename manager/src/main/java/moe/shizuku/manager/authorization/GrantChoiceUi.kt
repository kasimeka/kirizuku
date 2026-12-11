package moe.shizuku.manager.authorization

import androidx.annotation.StringRes
import moe.shizuku.manager.R

@StringRes
fun TemporaryGrantPreset.labelRes(): Int =
    when (this) {
        TemporaryGrantPreset.ONE_MINUTE -> R.string.grant_duration_1_minute
        TemporaryGrantPreset.FIVE_MINUTES -> R.string.grant_duration_5_minutes
    }

@StringRes
fun GrantDurationUnit.labelRes(): Int =
    when (this) {
        GrantDurationUnit.MINUTES -> R.string.grant_duration_unit_minutes
        GrantDurationUnit.HOURS -> R.string.grant_duration_unit_hours
    }

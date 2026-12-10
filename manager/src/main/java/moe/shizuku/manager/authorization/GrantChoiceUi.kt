package moe.shizuku.manager.authorization

import androidx.annotation.StringRes
import moe.shizuku.manager.R

@StringRes
fun GrantChoice.labelRes(): Int =
    when (this) {
        GrantChoice.ONE_MINUTE -> R.string.grant_duration_1_minute
        GrantChoice.TEN_MINUTES -> R.string.grant_duration_10_minutes
        GrantChoice.ONE_HOUR -> R.string.grant_duration_1_hour
        GrantChoice.ONE_DAY -> R.string.grant_duration_1_day
        GrantChoice.PERMANENT -> R.string.grant_dialog_button_allow_always
    }

package moe.shizuku.manager.ext.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.review.Review
import moe.shizuku.manager.ext.review.ReviewTexts

/** Every change for good is shown to the user first. */
internal fun settingsReview(changes: Map<AndroidSetting, WantedValue>): Review<AndroidSetting> =
    Review(
        ReviewTexts(
            title = R.string.settings_review_title,
            explanation = R.string.settings_review_text,
            confirm = R.string.settings_review_change,
        ),
        changes.keys.toList(),
    ) { setting ->
        SettingRow(setting, changes.getValue(setting))
    }

@Composable
private fun SettingRow(setting: AndroidSetting, change: WantedValue) {
    Column {
        Text(setting.toString(), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(
                R.string.settings_review_values,
                change.current ?: stringResource(R.string.settings_review_not_set),
                change.wanted ?: stringResource(R.string.settings_review_not_set),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

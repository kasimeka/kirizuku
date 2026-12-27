package moe.shizuku.manager.ext.apps

import android.content.pm.PackageInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.review.Review
import moe.shizuku.manager.ext.review.ReviewTexts
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.UserChip
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.users.UserPackage

/** Shown before every uninstall, whatever the user allowed the extension earlier. */
internal fun uninstallReview(apps: Map<UserPackage, PackageInfo>, keepsData: Boolean): Review<UserPackage> =
    Review(
        ReviewTexts(
            title = R.string.uninstall_review_title,
            explanation = if (keepsData) R.string.uninstall_review_keeps_data else R.string.uninstall_review_text,
            confirm = R.string.uninstall_review_confirm,
        ),
        apps.keys.toList(),
    ) { app ->
        UninstallRow(app, apps.getValue(app))
    }

@Composable
private fun RowScope.UninstallRow(app: UserPackage, info: PackageInfo) {
    val pm = LocalContext.current.packageManager
    AppIcon(info)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            appLabel(pm, info),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            app.packageName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    UserChip(app.user)
}

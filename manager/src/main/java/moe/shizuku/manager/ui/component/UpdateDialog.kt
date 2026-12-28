package moe.shizuku.manager.ui.component

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.NoteBlock
import moe.shizuku.manager.utils.NoteSpan
import moe.shizuku.manager.utils.UpdateHelper
import moe.shizuku.manager.utils.parseReleaseNotes

/** What a newer release changed, and the one place an update is confirmed: nothing installs until Update is tapped. */
@Composable
fun UpdateDialog(
    release: UpdateHelper.Release,
    installProgress: UpdateHelper.InstallProgress,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val inProgress = installProgress != UpdateHelper.InstallProgress.Idle
    AppAlertDialog(
        onDismissRequest = { if (!inProgress) onDismiss() },
        title = { Text(stringResource(R.string.update_dialog_title, release.version.toString())) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.update_dialog_installed, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    release.changes.forEach { change ->
                        // Only a jump over several releases needs each one named; the title names a single one.
                        if (release.changes.size > 1) {
                            Text(
                                text = change.version.toString(),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        if (change.notes.isBlank()) {
                            Text(
                                stringResource(R.string.update_dialog_no_notes),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            ReleaseNotes(remember(change.notes) { parseReleaseNotes(change.notes) })
                        }
                    }
                    if (release.pageUrl.isNotEmpty()) {
                        Text(
                            text = link(stringResource(R.string.update_dialog_on_github), release.pageUrl),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
                if (release.move != null) {
                    Text(stringResource(R.string.move_update_note), style = MaterialTheme.typography.bodyMedium)
                }
                UpdateProgressSection(installProgress)
            }
        },
        confirmButton = {
            if (!inProgress) {
                PillButton(onClick = onUpdate) {
                    Text(stringResource(if (release.move == null) R.string.update else R.string.continue_label))
                }
            }
        },
        dismissButton = {
            if (!inProgress) {
                PillButtonQuiet(onClick = onDismiss) { Text(stringResource(R.string.update_dialog_later)) }
            }
        },
    )
}

@Composable
internal fun UpdateProgressSection(installProgress: UpdateHelper.InstallProgress) {
    val context = LocalContext.current
    when (installProgress) {
        UpdateHelper.InstallProgress.Idle -> Unit
        is UpdateHelper.InstallProgress.Downloading ->
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (val progress = installProgress.progress) {
                    is UpdateHelper.DownloadProgress.Determinate -> {
                        LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                        Text(
                            text =
                                stringResource(
                                    R.string.update_downloading_progress,
                                    Formatter.formatShortFileSize(context, progress.downloadedBytes),
                                    Formatter.formatShortFileSize(context, progress.totalBytes),
                                    progress.percent,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is UpdateHelper.DownloadProgress.Indeterminate -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text =
                                stringResource(
                                    R.string.update_downloading_bytes,
                                    Formatter.formatShortFileSize(context, progress.downloadedBytes),
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        is UpdateHelper.InstallProgress.Verifying ->
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.update_verifying),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        is UpdateHelper.InstallProgress.Installing ->
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.update_installing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
    }
}

@Composable
internal fun ReleaseNotes(blocks: List<NoteBlock>) {
    blocks.forEach { block ->
        val text = annotated(block.spans)
        when (block) {
            is NoteBlock.Heading ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            is NoteBlock.Bullet ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", style = MaterialTheme.typography.bodyMedium)
                    Text(text = text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            is NoteBlock.Paragraph -> Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun annotated(spans: List<NoteSpan>): AnnotatedString {
    val linkStyles = linkStyles()
    return buildAnnotatedString {
        spans.forEach { span ->
            when (span) {
                is NoteSpan.Plain -> append(span.text)
                is NoteSpan.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(span.text) }
                is NoteSpan.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(span.text) }
                is NoteSpan.Link -> withLink(LinkAnnotation.Url(span.url, linkStyles)) { append(span.text) }
            }
        }
    }
}

@Composable
private fun link(text: String, url: String): AnnotatedString {
    val linkStyles = linkStyles()
    return buildAnnotatedString { withLink(LinkAnnotation.Url(url, linkStyles)) { append(text) } }
}

@Composable
private fun linkStyles(): TextLinkStyles =
    TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))

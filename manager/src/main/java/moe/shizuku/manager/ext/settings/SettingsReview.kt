package moe.shizuku.manager.ext.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet

internal data class ReviewedChange(val setting: AndroidSetting, val current: String?, val wanted: String)

/** What the user made of a list of changes. */
internal sealed interface Reviewed {
    data class Allowed(val settings: Set<AndroidSetting>) : Reviewed

    /** Also when the extension's screen was closed over it. */
    data object Refused : Reviewed

    /** The extension's screen is not open, so there is nowhere to ask. */
    data object NotShown : Reviewed

    data object Busy : Reviewed
}

/** Every change for good is shown to the user first, on the screen of the extension that wants it. */
internal object SettingsReviews {
    private const val ANSWER_MS_MAX = 10 * 60_000L

    internal class Review(val changes: List<ReviewedChange>) {
        val answer = CompletableDeferred<Reviewed>()
    }

    private val shown: MutableSet<ExtensionId> = ConcurrentHashMap.newKeySet()
    private val open = MutableStateFlow<Map<ExtensionId, Review>>(emptyMap())

    fun setShown(id: ExtensionId, isShown: Boolean) {
        val _ = if (isShown) shown.add(id) else shown.remove(id)
    }

    suspend fun ask(id: ExtensionId, changes: List<ReviewedChange>): Reviewed {
        if (id !in shown) return Reviewed.NotShown
        val review = Review(changes)
        open.update { if (id in it) it else it + (id to review) }
        if (open.value[id] !== review) return Reviewed.Busy
        return try {
            withTimeoutOrNull(ANSWER_MS_MAX) { review.answer.await() } ?: Reviewed.Refused
        } finally {
            open.update { it - id }
        }
    }

    fun cancel(id: ExtensionId) {
        open.value[id]?.answer?.complete(Reviewed.Refused)
    }

    @Composable
    fun Dialog(id: ExtensionId, extensionName: String) {
        val reviews by open.collectAsState()
        val review = reviews[id] ?: return
        ReviewDialog(extensionName, review)
    }
}

@Composable
internal fun ReviewDialog(extensionName: String, review: SettingsReviews.Review) {
    var allowed by remember(review) { mutableStateOf(review.changes.map { it.setting }.toSet()) }
    val refuse: () -> Unit = { review.answer.complete(Reviewed.Refused) }
    AppAlertDialog(
        onDismissRequest = refuse,
        title = { Text(stringResource(R.string.settings_review_title, extensionName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_review_text), style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    review.changes.forEach { change ->
                        ReviewRow(change, change.setting in allowed) { isAllowed ->
                            allowed = if (isAllowed) allowed + change.setting else allowed - change.setting
                        }
                    }
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PillButton(
                    onClick = { review.answer.complete(Reviewed.Allowed(allowed)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = allowed.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.settings_review_change, allowed.size))
                }
                PillButtonQuiet(onClick = refuse, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.deny))
                }
            }
        },
    )
}

@Composable
private fun ReviewRow(change: ReviewedChange, isAllowed: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier =
            Modifier.fillMaxWidth().toggleable(value = isAllowed, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = isAllowed, onCheckedChange = null, modifier = Modifier.heightIn(min = 48.dp))
        Column {
            Text(change.setting.toString(), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(
                    R.string.settings_review_values,
                    change.current ?: stringResource(R.string.settings_review_not_set),
                    change.wanted,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

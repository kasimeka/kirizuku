package moe.shizuku.manager.ext.review

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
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
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet

/** What the user made of a list of changes. */
internal sealed interface Reviewed<out K> {
    data class Allowed<K>(val keys: Set<K>) : Reviewed<K>

    /** Also when the extension's screen was closed over it. */
    data object Refused : Reviewed<Nothing>

    /** The extension's screen is not open, so there is nowhere to ask. */
    data object NotShown : Reviewed<Nothing>

    data object Busy : Reviewed<Nothing>
}

/** The words around the list. */
internal data class ReviewTexts(
    /** Takes the extension's name. */
    @param:StringRes val title: Int,
    @param:StringRes val explanation: Int,
    /** Takes how many are ticked. */
    @param:StringRes val confirm: Int,
)

/** What an extension may only do once the user has seen all of it, on the screen of that extension. */
internal class Review<K>(
    val texts: ReviewTexts,
    val keys: List<K>,
    val row: @Composable RowScope.(K) -> Unit,
) {
    val answer = CompletableDeferred<Reviewed<K>>()

    fun refuse() {
        answer.complete(Reviewed.Refused)
    }
}

internal object ExtensionReviews {
    private const val ANSWER_MS_MAX = 10 * 60_000L

    private val shown: MutableSet<ExtensionId> = ConcurrentHashMap.newKeySet()
    private val open = MutableStateFlow<Map<ExtensionId, Review<*>>>(emptyMap())

    fun setShown(id: ExtensionId, isShown: Boolean) {
        val _ = if (isShown) shown.add(id) else shown.remove(id)
    }

    suspend fun <K> ask(id: ExtensionId, review: Review<K>): Reviewed<K> {
        if (id !in shown) return Reviewed.NotShown
        open.update { if (id in it) it else it + (id to review) }
        if (open.value[id] !== review) return Reviewed.Busy
        return try {
            withTimeoutOrNull(ANSWER_MS_MAX) { review.answer.await() } ?: Reviewed.Refused
        } finally {
            open.update { it - id }
        }
    }

    fun cancel(id: ExtensionId) {
        open.value[id]?.refuse()
    }

    @Composable
    fun Dialog(id: ExtensionId, extensionName: String) {
        val reviews by open.collectAsState()
        reviews[id]?.let { ReviewDialog(extensionName, it) }
    }
}

@Composable
internal fun <K> ReviewDialog(extensionName: String, review: Review<K>) {
    var ticks by remember(review) { mutableStateOf(ReviewTicks(review.keys)) }
    AppAlertDialog(
        onDismissRequest = review::refuse,
        title = { Text(stringResource(review.texts.title, extensionName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(review.texts.explanation), style = MaterialTheme.typography.bodyMedium)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(review.keys) { key ->
                        ReviewRow(key in ticks.ticked, { ticks = ticks.with(key, it) }) { review.row(this, key) }
                    }
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PillButton(
                    onClick = { review.answer.complete(Reviewed.Allowed(ticks.ticked)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = ticks.ticked.isNotEmpty(),
                ) {
                    Text(stringResource(review.texts.confirm, ticks.ticked.size))
                }
                PillButtonQuiet(onClick = review::refuse, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.deny))
                }
            }
        },
    )
}

@Composable
private fun ReviewRow(isTicked: Boolean, onChange: (Boolean) -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(value = isTicked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = isTicked, onCheckedChange = null, modifier = Modifier.heightIn(min = 48.dp))
        content()
    }
}

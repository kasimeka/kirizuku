package moe.shizuku.manager.ui.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** The heading over a group of cards, in the accent, so a long page reads as deliberate groups. */
@Composable
internal fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics { heading() },
    )
}

/** A title inside a list or a form, above the rows it names. */
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() },
    )
}

/** A small line of explanation in a list; [error] when it is the answer to something that went wrong. */
@Composable
internal fun Note(text: String, modifier: Modifier = Modifier, error: Boolean = false) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What a page says in place of its list when there is nothing to show, centred where the list would be. */
@Composable
internal fun EmptyMessage(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    CenteredMessage {
        Text(
            text = text,
            modifier = modifier,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = color,
        )
    }
}

/** An indicator for a shorter wait would only flash. */
private const val WAIT_UNNOTICED_MS = 200L

/** The page's own loading state, centred where its list will be. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LoadingMessage() {
    val isShown by
        produceState(initialValue = false) {
            delay(WAIT_UNNOTICED_MS)
            value = true
        }
    CenteredMessage { if (isShown) LoadingIndicator() }
}

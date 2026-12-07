package moe.shizuku.manager.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A page's lazy list with the scroll-to-top button over it; [overlay] draws between the two. */
// The trailing `content` is the list's items, as in LazyColumn, so the composable `overlay` comes before it.
@Suppress("ComposableLambdaParameterNaming", "ComposableLambdaParameterPosition")
@Composable
internal fun ScrollingList(
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier.fillMaxSize(),
    contentPadding: PaddingValues = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = bottomPadding),
    spacing: Dp = 8.dp,
    overlay: @Composable BoxScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    Box(modifier = modifier) {
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = listModifier,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
        overlay()
        ScrollToTopButton(
            listState = listState,
            bottomPadding = bottomPadding,
            modifier = Modifier.align(Alignment.BottomEnd),
        )
    }
}

package moe.shizuku.manager.ext.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.toolbox.files.sizeText
import moe.shizuku.manager.toolbox.log.Logcat
import moe.shizuku.manager.toolbox.log.clockTime
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.WithTooltip

/** How far from its end a log may be and still be read along. */
private const val LOG_FOLLOW_SLACK = 3

private fun LazyListState.isNearEnd(): Boolean =
    (layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= layoutInfo.totalItemsCount - 1 - LOG_FOLLOW_SLACK

@Composable
internal fun RenderCodeLog(node: UiNode.CodeLog, onClick: (String) -> Unit) {
    val listState = rememberLazyListState()
    val lines = node.lines

    LaunchedEffect(node.scrollToIndex, node.scrollToToken) {
        val target = node.scrollToIndex ?: return@LaunchedEffect
        if (target in lines.indices) listState.animateScrollToItem(target)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (lines.isEmpty()) {
            node.emptyText?.let { EmptyMessage(it) }
        } else {
            LogLines(
                listState = listState,
                size = lines.size,
                newest = lines.last().id,
                isFollowed = node.autoFollow,
                keyAt = { lines[it].id },
            ) { index ->
                val row: @Composable () -> Unit = {
                    LogRow(lines[index], node.highlightQuery, index == node.activeMatchIndex, onClick)
                }
                if (node.selectable) SelectionContainer { row() } else row()
            }
        }
        if (node.showJumpToBottom && listState.canScrollForward && lines.isNotEmpty()) {
            JumpButtons { JumpToNewest(listState, lines.size, node.jumpToBottomLabel) }
        }
    }
}

@Composable
internal fun RenderLiveLog(node: UiNode.LiveLog) {
    when (node.source) {
        LOGCAT_CAPTURE -> LogcatCapture(node)
    }
}

@Composable
private fun LogcatCapture(node: UiNode.LiveLog) {
    val live by
        remember(node.query) { Logcat.live(node.query) }
            .collectAsStateWithLifecycle(initialValue = remember(node.query) { Logcat.liveNow(node.query) })
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val lines = live.lines

    Column(modifier = Modifier.fillMaxSize()) {
        if (live.count > 0) {
            Text(
                text =
                    stringResource(
                        R.string.live_log_status,
                        pluralStringResource(R.plurals.live_log_lines, live.count, live.count),
                        sizeText(live.bytes),
                    ),
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Box(modifier = Modifier.fillMaxSize()) {
            if (lines.isEmpty()) {
                node.emptyText?.let { EmptyMessage(it) }
            } else {
                LogLines(
                    listState = listState,
                    size = lines.size,
                    newest = lines.last().id,
                    isFollowed = live.isRunning,
                    keyAt = { lines[it].id },
                ) { index ->
                    LogRow(remember(lines[index]) { lines[index].drawn() }, node.query, isActiveMatch = false) {}
                }
                JumpButtons {
                    val crashLabel = node.jumpToCrashLabel
                    val crashAt = live.crashAt
                    if (crashLabel != null && crashAt != null) {
                        JumpButton(crashLabel, Icons.Outlined.BugReport) {
                            scope.launch { listState.scrollToItem(crashAt) }
                        }
                    }
                    if (listState.canScrollForward) JumpToNewest(listState, lines.size, label = null)
                }
            }
        }
    }
}

private fun Logcat.Line.drawn(): UiLogLine =
    UiLogLine(
        id = id.toString(),
        prefix = clockTime(at),
        boldTag = tag,
        text = message,
        tone =
            when {
                crash -> LogLineTone.CRASH
                level == 'E' || level == 'F' -> LogLineTone.ERROR
                level == 'W' -> LogLineTone.TERTIARY
                level == 'D' || level == 'V' -> LogLineTone.MUTED
                else -> LogLineTone.DEFAULT
            },
    )

@Composable
private fun LogLines(
    listState: LazyListState,
    size: Int,
    newest: Any,
    isFollowed: Boolean,
    keyAt: (Int) -> Any,
    row: @Composable (Int) -> Unit,
) {
    // As the last scroll left it: once many lines come at a time, where it stands no longer tells.
    var isAtEnd by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.filterNot { it }.collect { _ -> isAtEnd = listState.isNearEnd() }
    }
    LaunchedEffect(newest, isFollowed) {
        if (isFollowed && isAtEnd && !listState.isScrollInProgress) listState.scrollToItem(size - 1)
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(count = size, key = keyAt) { index -> row(index) }
    }
}

@Composable
private fun BoxScope.JumpButtons(content: @Composable () -> Unit) {
    Column(modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)) { content() }
}

@Composable
private fun JumpToNewest(listState: LazyListState, size: Int, label: String?) {
    val scope = rememberCoroutineScope()
    JumpButton(label ?: stringResource(R.string.shell_jump_to_newest), Icons.Rounded.KeyboardDoubleArrowDown) {
        scope.launch { listState.animateScrollToItem(size - 1) }
    }
}

@Composable
private fun JumpButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    WithTooltip(label = label) {
        SmallFloatingActionButton(onClick = onClick) { Icon(icon, contentDescription = label) }
    }
}

@Composable
private fun LogRow(line: UiLogLine, query: String?, isActiveMatch: Boolean, onClick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink =
        when (line.tone) {
            LogLineTone.DEFAULT -> colors.onSurface
            LogLineTone.PRIMARY -> colors.primary
            LogLineTone.TERTIARY -> colors.tertiary
            LogLineTone.ERROR -> colors.error
            LogLineTone.CRASH -> colors.onErrorContainer
            LogLineTone.MUTED -> colors.onSurfaceVariant
        }
    val match =
        if (isActiveMatch) {
            SpanStyle(background = colors.primary, color = colors.onPrimary)
        } else {
            SpanStyle(background = colors.tertiaryContainer, color = colors.onTertiaryContainer)
        }
    val written = buildAnnotatedString {
        if (!line.prefix.isNullOrEmpty()) append("${line.prefix}  ")
        if (!line.boldTag.isNullOrEmpty()) {
            pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
            append(line.boldTag)
            pop()
            append("  ")
        }
        val start = length
        append(line.text)
        matchesOf(line.text, query).forEach { addStyle(match, start + it.first, start + it.last + 1) }
    }
    Text(
        text = written,
        modifier =
            Modifier.fillMaxWidth()
                .background(if (line.tone == LogLineTone.CRASH) colors.errorContainer else Color.Transparent)
                .then(line.clickableId?.let { id -> Modifier.clickable { onClick(id) } } ?: Modifier)
                .padding(horizontal = 4.dp, vertical = 1.dp),
        color = ink,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
    )
}

/** Where [query] stands in [text], whatever the case. */
internal fun matchesOf(text: String, query: String?): List<IntRange> {
    if (query.isNullOrEmpty()) return emptyList()
    return generateSequence(text.indexOf(query, ignoreCase = true)) {
            text.indexOf(query, it + query.length, ignoreCase = true)
        }
        .takeWhile { it >= 0 }
        .map { it until it + query.length }
        .toList()
}

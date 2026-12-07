package moe.shizuku.manager.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.HidingGrants
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.HidingOpening
import moe.shizuku.manager.manage.Signal
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.ui.Detail
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedCard

/** No hidden/shown state: that changes with the foreground app and would be stale within the second. */
private data class ModeRow(
    val signal: Signal,
    val enabled: Boolean,
    val listed: Int,
    /** Applying it would take down the Shizuku session riding that same wire. */
    val carriesSession: Boolean,
)

/** All six hiding modes with their own switches; each row still opens its list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HidingScreen(
    bottomPadding: Dp,
    onBack: () -> Unit,
    onOpenDetail: (Detail) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var rows by remember { mutableStateOf<List<ModeRow>>(emptyList()) }
    var restartOnOpen by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }

    // The lists have switches too, so re-read on return.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }

    LaunchedEffect(refresh) {
        restartOnOpen = HidingOpening.isRestartOnOpenEnabled()
        rows =
            withContext(Dispatchers.IO) {
                // Most people reach hiding here first, so the two grants are asked for quietly.
                HidingGrants.ensureQuietly()

                Signal.entries.map { signal ->
                    ModeRow(
                        signal = signal,
                        enabled = HidingLists.isSignalEnabled(signal),
                        listed = HidingLists.appsFor(signal).size,
                        carriesSession = Hiding.carriesSession(signal),
                    )
                }
            }
    }

    /** The switch moves with the tap and the read-back settles it. */
    fun setEnabled(signal: Signal, enabled: Boolean) {
        rows = rows.map { row -> if (row.signal == signal) row.copy(enabled = enabled) else row }

        scope.launch {
            withContext(Dispatchers.IO) {
                HidingLists.setSignalEnabled(signal, enabled)
                HidingWatchService.refresh(context)
            }
            refresh++
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.hiding), onBack)

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 4.dp,
                    end = 16.dp,
                    bottom = bottomPadding,
                ),
        ) {
            items(rows, key = { it.signal.name }) { row ->
                val feature = AppToggleFeature.entries.firstOrNull { it.signal == row.signal }

                SegmentedCard {
                    ListItem(
                        modifier =
                            Modifier.clickable(enabled = feature != null) {
                                feature?.let { Detail.of(it) }?.let(onOpenDetail)
                            },
                        leadingContent = {
                            feature?.let { toggle -> FeaturePlateIcon(toggle.icon) }
                        },
                        headlineContent = { Text(stringResource(row.signal.labelRes)) },
                        supportingContent = {
                            Column {
                                Text(
                                    text =
                                        if (row.enabled) {
                                            stringResource(R.string.hiding_hidden_count, row.listed)
                                        } else {
                                            stringResource(R.string.disabled)
                                        }
                                )

                                // Over this wire, the mode can do nothing.
                                if (row.carriesSession) {
                                    Text(
                                        text =
                                            stringResource(
                                                if (row.signal == Signal.WIRELESS_DEBUGGING) {
                                                    R.string.hiding_carries_session_wireless
                                                } else {
                                                    R.string.hiding_carries_session_usb
                                                }
                                            ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        },
                        trailingContent = {
                            ExpressiveSwitch(
                                checked = row.enabled,
                                onCheckedChange = { setEnabled(row.signal, it) },
                            )
                        },
                    )
                }
            }

            item {
                SegmentedCard {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.hiding_restart_on_open)) },
                        supportingContent = {
                            Text(stringResource(R.string.hiding_restart_on_open_summary))
                        },
                        trailingContent = {
                            ExpressiveSwitch(
                                checked = restartOnOpen,
                                onCheckedChange = { checked ->
                                    restartOnOpen = checked
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            HidingOpening.setRestartOnOpen(checked)
                                        }
                                        refresh++
                                    }
                                },
                            )
                        },
                    )
                }
            }
        }
    }
}

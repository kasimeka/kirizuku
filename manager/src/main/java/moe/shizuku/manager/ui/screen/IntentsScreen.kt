package moe.shizuku.manager.ui.screen

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import rikka.core.util.ClipboardUtils

/** The runtime package: a hidden copy answers to its own name, not the build-time one. */
private val PACKAGE: String
    get() = ShizukuApplication.appContext.packageName

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IntentsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var token by remember { mutableStateOf(ShizukuSettings.getAuthToken()) }
    var requireToken by remember { mutableStateOf(ShizukuSettings.getRequireIntentToken()) }

    fun copy(label: String, text: String) {
        if (ClipboardUtils.put(context, text)) {
            Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.intents_title), onBack)

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                item {
                    Text(
                        text = stringResource(R.string.intents_description),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                item {
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_require_token)) },
                                supportingContent = {
                                    Text(stringResource(R.string.intents_require_token_summary))
                                },
                                switchState = requireToken,
                                onSwitchChange = { checked ->
                                    requireToken = checked
                                    ShizukuSettings.setRequireIntentToken(checked)
                                },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_token)) },
                                supportingContent = {
                                    Text(token, fontFamily = FontFamily.Monospace)
                                },
                                trailingContent = {
                                    PillButtonQuiet(onClick = { copy("Copied", token) }) {
                                        Text(stringResource(R.string.copy))
                                    }
                                },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_regenerate)) },
                                trailingContent = {
                                    PillButtonQuiet(
                                        onClick = {
                                            token = ShizukuSettings.generateAuthToken()
                                        }
                                    ) {
                                        Text(stringResource(R.string.intents_regenerate))
                                    }
                                },
                            )
                        }
                        // The one broadcast this app sends, which an automation must match to react to Shizuku stopping
                        // (#80).
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_status_broadcast)) },
                                supportingContent = {
                                    Column {
                                        Text("$PACKAGE.SHIZUKU_CHANGED", fontFamily = FontFamily.Monospace)
                                        Text(stringResource(R.string.intents_status_broadcast_extra))
                                    }
                                },
                                trailingContent = {
                                    PillButtonQuiet(onClick = { copy("Copied", "$PACKAGE.SHIZUKU_CHANGED") }) {
                                        Text(stringResource(R.string.copy))
                                    }
                                },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.intents_adb_command)) },
                                supportingContent = {
                                    Column {
                                        Text(Starter.adbCommand, fontFamily = FontFamily.Monospace)
                                        Text(stringResource(R.string.intents_adb_command_linked))
                                        Text(Starter.linkedAdbCommand, fontFamily = FontFamily.Monospace)
                                    }
                                },
                                trailingContent = {
                                    PillButtonQuiet(onClick = { copy("Copied", Starter.adbCommand) }) {
                                        Text(stringResource(R.string.copy))
                                    }
                                },
                            )
                        }
                    }
                }

                item {
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            CopyRow(
                                label = stringResource(R.string.start),
                                value = broadcast("$PACKAGE.START", token.takeIf { requireToken }),
                                onCopy = { copy("Copied", it) },
                            )
                        }
                        item {
                            CopyRow(
                                label = stringResource(R.string.stop),
                                value = broadcast("$PACKAGE.STOP", token.takeIf { requireToken }),
                                onCopy = { copy("Copied", it) },
                            )
                        }
                        item {
                            CopyRow(
                                label = stringResource(R.string.intents_watchdog_on),
                                value = broadcast("$PACKAGE.WATCHDOG_ON", token.takeIf { requireToken }),
                                onCopy = { copy("Copied", it) },
                            )
                        }
                        item {
                            CopyRow(
                                label = stringResource(R.string.intents_watchdog_off),
                                value = broadcast("$PACKAGE.WATCHDOG_OFF", token.takeIf { requireToken }),
                                onCopy = { copy("Copied", it) },
                            )
                        }
                        item {
                            CopyRow(
                                label = stringResource(R.string.intents_watchdog_toggle),
                                value = broadcast("$PACKAGE.WATCHDOG_TOGGLE", token.takeIf { requireToken }),
                                onCopy = { copy("Copied", it) },
                            )
                        }
                    }
                }

                // Action and package as separate values, as automation apps ask for them (#121).
                item {
                    Text(
                        text = stringResource(R.string.intents_values),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }

                item {
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            CopyRow(
                                label = stringResource(R.string.package_label),
                                value = PACKAGE,
                                onCopy = { copy("Copied", it) },
                            )
                        }
                        actions.forEach { (label, action) ->
                            item {
                                CopyRow(
                                    label =
                                        stringResource(
                                            R.string.intents_action_for,
                                            stringResource(label),
                                        ),
                                    value = "$PACKAGE.$action",
                                    onCopy = { copy("Copied", it) },
                                )
                            }
                        }
                    }
                }
            }

            ScrollToTopButton(
                listState = listState,
                bottomPadding = 16.dp,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

@Composable
private fun CopyRow(label: String, value: String, onCopy: (String) -> Unit) {
    SegmentedListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(value, fontFamily = FontFamily.Monospace) },
        trailingContent = {
            PillButtonQuiet(onClick = { onCopy(value) }) {
                Text(stringResource(R.string.copy))
            }
        },
    )
}

private val actions =
    listOf(
        R.string.start to "START",
        R.string.stop to "STOP",
        R.string.intents_watchdog_on to "WATCHDOG_ON",
        R.string.intents_watchdog_off to "WATCHDOG_OFF",
        R.string.intents_watchdog_toggle to "WATCHDOG_TOGGLE",
    )

/** `-p` addresses the broadcast to this package rather than every app that declares the action. */
private fun broadcast(action: String, token: String?): String = buildString {
    append("adb shell am broadcast -a ").append(action)
    append(" -p ").append(PACKAGE)
    if (token != null) {
        append(" --es auth ").append(token)
    }
}

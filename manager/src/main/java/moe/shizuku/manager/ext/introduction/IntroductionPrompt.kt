package moe.shizuku.manager.ext.introduction

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.store.ExtensionSessions
import moe.shizuku.manager.ext.store.ExtensionToolboxItem
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedListItem

/**
 * Covers the whole app, as an extension's own page opens inside it: one can be looked at while it is off. Nothing of it
 * but that page runs then, and whatever needs a permission asks to turn it on first.
 */
@Composable
internal fun IntroductionPrompt(
    items: List<ExtensionToolboxItem>,
    onTurnOn: (ExtensionToolboxItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val sessions = viewModel<ExtensionSessions>(key = "introduction")
    var shown by remember { mutableStateOf<ExtensionToolboxItem?>(null) }
    val close = {
        shown = null
        sessions.keepOnly(emptyList())
    }
    DisposableEffect(sessions) { onDispose { sessions.keepOnly(emptyList()) } }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding()) {
                when (val item = shown) {
                    null -> Summaries(items, onOpen = { shown = it }, onTurnOn = onTurnOn, onDismiss = onDismiss)
                    else -> {
                        val turnOn = {
                            close()
                            onTurnOn(item)
                        }
                        Column(Modifier.weight(1f)) {
                            item.Screen(onBack = close, sessions = sessions, onTurnOn = turnOn)
                        }
                        OffBar(onTurnOn = turnOn)
                    }
                }
            }
        }
    }
}

@Composable
private fun Summaries(
    items: List<ExtensionToolboxItem>,
    onOpen: (ExtensionToolboxItem) -> Unit,
    onTurnOn: (ExtensionToolboxItem) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.introduction_title), style = MaterialTheme.typography.headlineMedium)
            items.forEach { Summary(it, onOpen = { onOpen(it) }, onTurnOn = { onTurnOn(it) }) }
        }
        PillButtonQuiet(onDismiss, Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(stringResource(R.string.ext_app_offer_dismiss))
        }
    }
}

@Composable
private fun Summary(item: ExtensionToolboxItem, onOpen: () -> Unit, onTurnOn: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SegmentedCard {
            SegmentedListItem(
                headlineContent = { Text(item.title) },
                supportingContent = { Text(stringResource(R.string.introduction_look)) },
                leadingContent = { Icon(item.icon, contentDescription = null) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                onClick = onOpen,
            )
        }
        item.extension.manifest.introduction.forEach { line ->
            Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•")
                Text(line, style = MaterialTheme.typography.bodyMedium)
            }
        }
        PillButton(onTurnOn, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ext_turn_on)) }
    }
}

@Composable
private fun OffBar(onTurnOn: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.introduction_off), Modifier.weight(1f))
            PillButton(onTurnOn) { Text(stringResource(R.string.ext_turn_on)) }
        }
    }
}

/** In place of the question for a permission, for an extension that is only looked at. */
@Composable
internal fun TurnOnFirstDialog(name: String, onTurnOn: () -> Unit, onDismiss: () -> Unit) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.introduction_first_title, name)) },
        text = { Text(stringResource(R.string.introduction_first)) },
        confirmButton = {
            PillButton(onTurnOn) { Text(stringResource(R.string.ext_turn_on)) }
        },
        dismissButton = {
            PillButtonQuiet(onDismiss) { Text(stringResource(R.string.ext_app_offer_dismiss)) }
        },
    )
}

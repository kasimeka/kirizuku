package moe.shizuku.manager.ui.screen

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.store.ExtensionCatalog
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.ext.store.ExtensionUpdate
import moe.shizuku.manager.ext.store.InstallResult
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ReleaseNotes
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.utils.parseReleaseNotes

/** What became of one update that the user asked for. */
private sealed interface UpdateOutcome {
    data class Installed(val name: String) : UpdateOutcome

    /** The new version asks for capabilities the installed one did not have, which the user sees first. */
    data class NeedsReview(val install: PendingExtensionInstall) : UpdateOutcome

    data class Failed(val reason: String) : UpdateOutcome
}

/** The updates on offer, for the manager's own check and for the one made when the app is opened. */
@Stable
internal class ExtensionUpdatesState {
    var offered by mutableStateOf<List<ExtensionUpdate>>(emptyList())
        private set

    var installing by mutableStateOf(false)

    var review by mutableStateOf<PendingExtensionInstall?>(null)

    fun offer(updates: List<ExtensionUpdate>) {
        offered = updates
    }

    fun drop(update: ExtensionUpdate) {
        offered = offered - update
    }
}

private suspend fun install(store: ExtensionStore, update: ExtensionUpdate): UpdateOutcome {
    val bytes = ExtensionCatalog.downloadAsset(update.asset) ?: return UpdateOutcome.Failed("download failed")
    return withContext(Dispatchers.IO) {
        when (val inspected = store.inspectPackage(bytes, update.asset.name)) {
            is ManifestResult.Err -> UpdateOutcome.Failed(inspected.reason)
            is ManifestResult.Ok -> {
                val manifest = inspected.manifest
                if ((manifest.capabilities - update.extension.manifest.capabilities).isNotEmpty()) {
                    UpdateOutcome.NeedsReview(
                        PendingExtensionInstall(update.asset.name, bytes, manifest, update.repoFullName)
                    )
                } else {
                    store.installPackage(bytes, update.asset.name, update.repoFullName).asOutcome()
                }
            }
        }
    }
}

private fun InstallResult.asOutcome(): UpdateOutcome =
    when (this) {
        is InstallResult.Ok -> UpdateOutcome.Installed(manifest.name)
        is InstallResult.Err -> UpdateOutcome.Failed(reason)
    }

/** The updates in [state] with what each release changed; nothing installs until it is tapped. */
@Composable
internal fun ExtensionUpdateDialogs(
    state: ExtensionUpdatesState,
    onInstalled: () -> Unit = {},
    onFailed: (ExtensionUpdate) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { ExtensionHost.store(context) }

    fun say(outcome: UpdateOutcome) {
        val text =
            when (outcome) {
                is UpdateOutcome.Installed -> resources.getString(R.string.ext_installed, outcome.name)
                is UpdateOutcome.Failed -> resources.getString(R.string.ext_install_failed, outcome.reason)
                is UpdateOutcome.NeedsReview -> return
            }
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    fun update(updates: List<ExtensionUpdate>) {
        scope.launch {
            state.installing = true
            for (update in updates) {
                val outcome = install(store, update)
                say(outcome)
                when (outcome) {
                    is UpdateOutcome.Installed -> {
                        state.drop(update)
                        onInstalled()
                    }
                    is UpdateOutcome.Failed -> onFailed(update)
                    is UpdateOutcome.NeedsReview -> {
                        state.drop(update)
                        state.review = outcome.install
                        // The rest stay on offer behind the review.
                        break
                    }
                }
            }
            state.installing = false
        }
    }

    val review = state.review
    if (review != null) {
        CapabilityReviewDialog(
            manifest = review.manifest,
            onDismiss = { state.review = null },
            onConfirm = {
                state.review = null
                scope.launch {
                    val outcome =
                        withContext(Dispatchers.IO) {
                            store.installPackage(review.bytes, review.fileName, review.sourceRepo).asOutcome()
                        }
                    say(outcome)
                    if (outcome is UpdateOutcome.Installed) onInstalled()
                }
            },
        )
    } else if (state.offered.isNotEmpty()) {
        AppAlertDialog(
            onDismissRequest = { if (!state.installing) state.offer(emptyList()) },
            title = { Text(stringResource(R.string.ext_updates_title)) },
            text = { UpdatesByRepository(state.offered, state.installing) { update(listOf(it)) } },
            dismissButton = {
                PillButtonQuiet(enabled = !state.installing, onClick = { state.offer(emptyList()) }) {
                    Text(stringResource(R.string.update_dialog_later))
                }
            },
            confirmButton = {
                if (state.offered.size > 1) {
                    PillButton(enabled = !state.installing, onClick = { update(state.offered) }) {
                        Text(stringResource(R.string.ext_update_all))
                    }
                }
            },
        )
    }
}

/** A repository releases its extensions together, so its notes are shown once, under all of them. */
@Composable
private fun UpdatesByRepository(
    updates: List<ExtensionUpdate>,
    installing: Boolean,
    onUpdate: (ExtensionUpdate) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        updates
            .groupBy { it.repoFullName }
            .forEach { (_, ofRepository) ->
                SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                    ofRepository.forEach { update ->
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(update.extension.manifest.name) },
                                supportingContent = { Text("${update.currentVersion} → ${update.latestVersion}") },
                                trailingContent = {
                                    PillButton(enabled = !installing, onClick = { onUpdate(update) }) {
                                        Text(stringResource(if (installing) R.string.ext_updating else R.string.update))
                                    }
                                },
                            )
                        }
                    }
                }
                val notes = ofRepository.first().changelog
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (notes.isBlank()) {
                        Text(stringResource(R.string.update_dialog_no_notes))
                    } else {
                        ReleaseNotes(remember(notes) { parseReleaseNotes(notes) })
                    }
                }
            }
    }
}

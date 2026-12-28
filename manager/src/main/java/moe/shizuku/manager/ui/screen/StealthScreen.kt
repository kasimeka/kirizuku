@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package moe.shizuku.manager.ui.screen

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.shizuku.manager.R
import moe.shizuku.manager.stealth.Action
import moe.shizuku.manager.stealth.MAX_DISPLAY_NAME_LENGTH
import moe.shizuku.manager.stealth.StealthTutorialViewModel
import moe.shizuku.manager.stealth.UiState
import moe.shizuku.manager.stealth.validateDisplayName
import moe.shizuku.manager.stealth.validatePackageName
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.televisionTextInput
import moe.shizuku.manager.utils.ORIGINAL_PACKAGE_NAME
import moe.shizuku.manager.utils.uninstallPackage
import rikka.core.util.ClipboardUtils

private const val CODE_SNIPPET =
    """
import android.content.Context
import rikka.shizuku.ShizukuProvider

private fun Context.shizukuPermission() =
    runCatching {
        packageManager.getPermissionInfo(ShizukuProvider.PERMISSION, 0)
    }.getOrNull()

fun Context.isShizukuInstalled() =
    shizukuPermission() != null

fun Context.getShizukuPackageName() =
    shizukuPermission()?.packageName
"""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StealthScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val vm: StealthTutorialViewModel = viewModel()
    val state by vm.uiState.observeAsState(UiState.Idle(HIDE))

    var packageName by rememberSaveable { mutableStateOf("") }
    var displayName by rememberSaveable { mutableStateOf("") }
    val asksToUninstall by vm.asksToUninstall.collectAsState()

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) vm.hide(tree)
        }

    val action = (state as? Idle)?.action ?: Action.HIDE
    val busy = state is Loading
    val packageNameError = packageName.validatePackageName()
    val displayNameError = displayName.validateDisplayName()
    val fieldsValid = packageNameError == null && displayNameError == null

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(BarTitle.Text(stringResource(R.string.tools_stealth)), navigation = BarNavigation.Back(onBack))

        if (busy) {
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                stealthNotes()

                if (action == HIDE) {
                    item { PackageNameField(packageName, { packageName = it }, packageNameError) }
                    // Both names are baked into the APK, so changing either later means hiding again.
                    item { DisplayNameField(displayName, { displayName = it }, displayNameError) }
                }

                // Unhide puts back a forwarding stub, not the app; the label alone cannot say that.
                if (action != HIDE) {
                    item {
                        Text(
                            text = stringResource(R.string.stealth_stub_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                item {
                    Button(
                        onClick = {
                            when (action) {
                                HIDE -> {
                                    vm.setNames(packageName.ifEmpty { null }, displayName.ifEmpty { null })
                                    picker.launch(null)
                                }

                                UNHIDE -> vm.unhide()

                                REHIDE ->
                                    context.uninstallPackage(ORIGINAL_PACKAGE_NAME) { _, _ ->
                                        vm.refresh()
                                    }
                            }
                        },
                        enabled = !busy && (action != HIDE || fieldsValid),
                    ) {
                        Text(stringResource(if (action == UNHIDE) R.string.stealth_unhide else R.string.hide))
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

    if (asksToUninstall) {
        AppAlertDialog(
            onDismissRequest = { vm.settleUninstall() },
            title = { Text(stringResource(R.string.stealth_uninstall_required)) },
            text = { Text(stringResource(R.string.stealth_uninstall_message)) },
            confirmButton = {
                PillButton(
                    onClick = {
                        vm.settleUninstall()
                        context.uninstallPackage(ORIGINAL_PACKAGE_NAME) { _, _ -> vm.refresh() }
                    }
                ) {
                    Text(stringResource(R.string.uninstall))
                }
            },
            dismissButton = {
                PillButtonQuiet(onClick = { vm.settleUninstall() }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    (state as? UiState.Error)?.error?.let { failure ->
        AppAlertDialog(
            onDismissRequest = { vm.refresh() },
            title = { Text(stringResource(R.string.error)) },
            text = { Text(failure.message ?: failure.javaClass.simpleName) },
            confirmButton = {
                PillButton(onClick = { vm.refresh() }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}

private fun LazyListScope.stealthNotes() {
    item { SnippetCard() }

    item {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            shape = MaterialTheme.shapes.large,
        ) {
            Text(
                text = stringResource(R.string.stealth_warning_detection),
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    item {
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            item {
                SegmentedListItem(headlineContent = { Text(stringResource(R.string.stealth_info_reconfigure)) })
            }
            item { SegmentedListItem(headlineContent = { Text(stringResource(R.string.stealth_info_rish)) }) }
            item { SegmentedListItem(headlineContent = { Text(stringResource(R.string.stealth_info_intents)) }) }
            item { SegmentedListItem(headlineContent = { Text(stringResource(R.string.stealth_info_update)) }) }
        }
    }
}

/** Copies a snippet for a developer whose "is Shizuku installed" check breaks while hidden. */
@Composable
private fun SnippetCard() {
    val context = LocalContext.current
    val resources = LocalResources.current
    Surface(
        modifier =
            Modifier.fillMaxWidth().clickable {
                if (ClipboardUtils.put(context, CODE_SNIPPET)) {
                    Toast.makeText(
                            context,
                            resources.getString(R.string.toast_copied_to_clipboard),
                            Toast.LENGTH_SHORT,
                        )
                        .show()
                }
            },
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.stealth_warning_compatibility),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.stealth_warning_compatibility_2),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.stealth_warning_compatibility_3),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun PackageNameField(value: String, onValue: (String) -> Unit, @StringRes error: Int?) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = Modifier.fillMaxWidth().televisionTextInput(OutlinedTextFieldDefaults.shape),
        label = { Text(stringResource(R.string.stealth_package_name)) },
        supportingText = { Text(stringResource(error ?: R.string.stealth_package_name_helper_text)) },
        isError = error != null,
        singleLine = true,
    )
}

@Composable
private fun DisplayNameField(value: String, onValue: (String) -> Unit, @PluralsRes error: Int?) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = Modifier.fillMaxWidth().televisionTextInput(OutlinedTextFieldDefaults.shape),
        label = { Text(stringResource(R.string.stealth_display_name)) },
        supportingText = {
            Text(
                error?.let { pluralStringResource(it, MAX_DISPLAY_NAME_LENGTH, MAX_DISPLAY_NAME_LENGTH) }
                    ?: stringResource(R.string.stealth_display_name_helper_text)
            )
        },
        isError = error != null,
        singleLine = true,
    )
}

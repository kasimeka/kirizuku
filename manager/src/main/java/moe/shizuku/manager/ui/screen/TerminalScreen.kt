package moe.shizuku.manager.ui.screen

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.Helps
import moe.shizuku.manager.R
import moe.shizuku.manager.log.AppEvent
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.beyondScreens
import rikka.compatibility.DeviceCompatibility
import rikka.core.util.ClipboardUtils

private const val SH_NAME = "kish"
private const val DEX_NAME = "kish.dex"
private const val TERMUX_INSTALL_CMD =
    "cd /sdcard/<folder> && install -m 400 $DEX_NAME \"\$PREFIX/lib/\" && install -m 700 $SH_NAME \"\$PREFIX/bin/\""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) {
                beyondScreens.launch {
                    val isWritten = withContext(Dispatchers.IO) { writeKish(context.applicationContext, tree) }
                    if (!isWritten) Toast.makeText(context, R.string.app_action_failed, Toast.LENGTH_LONG).show()
                }
            }
        }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(BarTitle.Text(stringResource(R.string.tools_terminal)), navigation = BarNavigation.Back(onBack))

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                // What kish is lives on the settings row; the screen goes straight to
                // the steps.
                item {
                    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.terminal_kish_export)) },
                                supportingContent = {
                                    Text(stringResource(R.string.terminal_kish_export_description, SH_NAME, DEX_NAME))
                                },
                                onClick = { picker.launch(null) },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.terminal_kish_install)) },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            stringResource(
                                                R.string.terminal_kish_install_description,
                                                SH_NAME,
                                                DEX_NAME,
                                            )
                                        )
                                        Text(
                                            text = TERMUX_INSTALL_CMD,
                                            fontFamily = FontFamily.Monospace,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                },
                                onClick = {
                                    if (ClipboardUtils.put(context, TERMUX_INSTALL_CMD)) {
                                        Toast.makeText(
                                                context,
                                                R.string.toast_copied_to_clipboard,
                                                Toast.LENGTH_SHORT,
                                            )
                                            .show()
                                    }
                                },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.terminal_kish_usage)) },
                                supportingContent = {
                                    Text(stringResource(R.string.terminal_kish_usage_description, SH_NAME))
                                },
                            )
                        }
                        item {
                            SegmentedListItem(
                                headlineContent = { Text(stringResource(R.string.settings_help)) },
                                onClick = {
                                    Helps.KISH.get()?.let { CustomTabsHelper.launchUrlOrCopy(context, it) }
                                },
                            )
                        }
                    }
                }

                if (runCatching { DeviceCompatibility.isMiui() }.getOrDefault(false)) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.terminal_tutorial_miui),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.terminal_tutorial_miui_2),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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

/** Over the files of an earlier export, which stay as they are when the folder cannot be written. */
// The folder's provider runs in another process, and whatever it throws arrives here.
@Suppress("TooGenericExceptionCaught")
private fun writeKish(context: Context, tree: Uri): Boolean =
    try {
        val present = documentsIn(context.contentResolver, tree)
        listOf(SH_NAME, DEX_NAME).forEach { name -> writeKishFile(context, tree, name, present[name]) }
        true
    } catch (e: Exception) {
        Log.event(AppEvent(KISH_EXPORT_FAILED, ErrorClass.of(e)))
        false
    }

/** By name. */
private fun documentsIn(cr: ContentResolver, tree: Uri): Map<String, Uri> {
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    return cr.query(children, columns, null, null, null)
        ?.use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(1) to cursor.getString(0) else null }
                .associate { (name, id) -> name to DocumentsContract.buildDocumentUriUsingTree(tree, id) }
        }
        .orEmpty()
}

private fun writeKishFile(context: Context, tree: Uri, name: String, present: Uri?) {
    val cr = context.contentResolver
    val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val document =
        present
            ?: DocumentsContract.createDocument(cr, folder, "application/octet-stream", name)
            ?: throw IOException("the folder refused a new file")
    val output = cr.openOutputStream(document, "wt") ?: throw IOException("the file could not be opened")
    output.use {
        context.assets.open(name).use { input ->
            if (name == SH_NAME) {
                val script = input.bufferedReader().readText().replace("MANAGER_PKG", context.packageName)
                output.write(script.toByteArray())
            } else {
                val _ = input.copyTo(output)
            }
        }
    }
}

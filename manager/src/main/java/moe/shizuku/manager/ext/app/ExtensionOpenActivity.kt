package moe.shizuku.manager.ext.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionToolboxItem
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.theme.ShizukuTheme

private sealed interface Shown {
    data object Loading : Shown

    /** Removed or turned off since its app was installed. */
    data object Unavailable : Shown

    /** [below] is the one that opened it, to go back to. */
    data class Extension(val item: ExtensionToolboxItem, val below: Extension?) : Shown
}

/** One extension in a task of its own, as its app opens it. The app is [extensionAppModule]'s. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class ExtensionOpenActivity : ComponentActivity() {
    private var shown by mutableStateOf<Shown>(Shown.Loading)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // After a rotation the files were handed over already.
        show(intent, isNew = savedInstanceState == null)
        setContent {
            ShizukuTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(
                        modifier =
                            Modifier.fillMaxSize()
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .windowInsetsPadding(WindowInsets.navigationBars),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (val now = shown) {
                            Shown.Loading -> LoadingIndicator()
                            Shown.Unavailable -> EmptyMessage(stringResource(R.string.ext_module_disabled_toast))
                            is Shown.Extension ->
                                now.item.Screen(
                                    onBack = {
                                        val below = now.below
                                        if (below == null) finishAndRemoveTask() else shown = below
                                    },
                                    onOpenExtension = { shown = Shown.Extension(it, below = now) },
                                )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent, isNew = true)
    }

    private fun show(intent: Intent, isNew: Boolean) {
        val item =
            intent
                .getStringExtra(EXTRA_EXTENSION)
                ?.let(ExtensionId::parse)
                ?.let(AppManager::inPlaceOf)
                ?.let(ExtensionHost::find)
                ?.let(::ExtensionToolboxItem)
        val manifest = item?.extension?.takeIf { it.enabled }?.manifest
        // Its own notification opens it too, which needs no app on the home screen.
        val isAllowed = manifest?.app != null || intent.action == ACTION_SHOW_OWN || intent.action == ACTION_OPEN
        if (item == null || manifest == null || !isAllowed) {
            shown = Shown.Unavailable
            return
        }
        nameTask(manifest.app?.name ?: manifest.name)
        // The extension asks for its files when it starts, so they are there before its screen is.
        shown = Shown.Loading
        lifecycleScope.launch {
            if (isNew) {
                withContext(Dispatchers.IO) {
                        if (intent.action == ACTION_SHOW_OWN) readOwn(applicationContext, intent, manifest.id)
                        else readOpened(applicationContext, intent, manifest.app?.opens.orEmpty())
                    }
                    ?.let { OpenedInbox.put(manifest.id, it) }
            }
            shown = Shown.Extension(item, below = null)
        }
    }

    private fun nameTask(name: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel(name).build())
        } else {
            @Suppress("DEPRECATION") // The builder is Android 13's.
            setTaskDescription(ActivityManager.TaskDescription(name))
        }
    }

    companion object {
        private const val EXTRA_EXTENSION = "moe.shizuku.manager.extra.EXTENSION"
        private const val ACTION_SHOW_OWN = "moe.shizuku.manager.action.SHOW_OWN"
        private const val ACTION_OPEN = "moe.shizuku.manager.action.OPEN_EXTENSION"

        internal fun opening(context: Context, extension: ExtensionId): Intent =
            Intent(
                    ACTION_OPEN,
                    Uri.fromParts("extension", extension.value, null),
                    context,
                    ExtensionOpenActivity::class.java,
                )
                .putExtra(EXTRA_EXTENSION, extension.value)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Opens [extension] with one of the private screenshots it took. */
        internal fun showing(context: Context, extension: ExtensionId, screenshot: Uri): Intent =
            Intent(ACTION_SHOW_OWN, screenshot, context, ExtensionOpenActivity::class.java)
                .putExtra(EXTRA_EXTENSION, extension.value)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

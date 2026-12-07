package moe.shizuku.manager.ui.screen

import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import moe.shizuku.manager.module.AdbModule
import moe.shizuku.manager.module.AdbModuleManager
import moe.shizuku.manager.module.ModuleCommandRequest
import moe.shizuku.manager.module.ModuleJsBridge
import moe.shizuku.manager.module.ModuleProp
import moe.shizuku.manager.module.ModuleSettings
import moe.shizuku.manager.ui.component.DetailTopBar

/** A module's page with no internet, whose bridge reaches only what the format grants and approved commands. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModuleWebUiScreen(
    module: AdbModule,
    active: Boolean = true,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val webRoot = module.webRoot ?: return

    var pendingCommand by remember { mutableStateOf<ModuleCommandRequest?>(null) }
    var approval by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }

    val approve: suspend (ModuleCommandRequest) -> Boolean = { request ->
        if (ModuleSettings.isTrusted(request.module.id)) {
            true
        } else {
            val answer = CompletableDeferred<Boolean>()
            approval = answer
            pendingCommand = request
            answer.await()
        }
    }

    // The page's own history first; when there is none the module screen's handler leaves.
    BackHandler(enabled = active && canGoBack) { webView?.goBack() }

    Column(modifier = Modifier.fillMaxSize()) {
        DetailTopBar(module.name, onBack)

        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { context ->
                WebView(context).apply {
                    webView = this

                    // The bridge's commands all go through the review, and the page has no network.
                    //noinspection SetJavaScriptEnabled
                    settings.javaScriptEnabled = true
                    settings.blockNetworkLoads = true
                    settings.allowFileAccess = true
                    settings.allowContentAccess = false

                    // So a fetch() of a file beside index.html is not refused.
                    settings.allowPageFileReads()

                    settings.domStorageEnabled = true

                    // The page cannot reach its own stylesheet offline, so a light page is darkened rather than
                    // glaring.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        settings.isAlgorithmicDarkeningAllowed = true
                    }

                    webViewClient =
                        object : WebViewClient() {
                            override fun doUpdateVisitedHistory(
                                view: WebView,
                                url: String?,
                                isReload: Boolean,
                            ) {
                                canGoBack = view.canGoBack()
                            }
                        }

                    addJavascriptInterface(
                        ModuleJsBridge(module, onOpenSettings) { command, timeoutSeconds ->
                            AdbModuleManager.runWebUiCommand(module, command, approve, timeoutSeconds)
                        },
                        "Shizuku",
                    )

                    loadUrl("file://${File(webRoot, ModuleProp.WEB_UI_ENTRY).absolutePath}")
                }
            },
        )
    }

    pendingCommand?.let { request ->
        CommandReviewDialog(
            request = request,
            onApprove = { trust ->
                if (trust) ModuleSettings.setTrusted(request.module.id, true)
                pendingCommand = null
                approval?.complete(true)
                approval = null
            },
            onReject = {
                pendingCommand = null
                approval?.complete(false)
                approval = null
            },
        )
    }
}

// Deprecated for a page that may come from anywhere; this one is a file in the module's own directory, and the
// replacement (serving it through WebViewAssetLoader) would change every URL the page knows itself by.
@Suppress("DEPRECATION")
private fun WebSettings.allowPageFileReads() {
    allowFileAccessFromFileURLs = true
}

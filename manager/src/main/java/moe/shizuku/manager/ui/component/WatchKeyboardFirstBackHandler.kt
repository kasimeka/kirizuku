package moe.shizuku.manager.ui.component

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import moe.shizuku.manager.ui.theme.LocalWatch

/** Back puts a watch keyboard away before it does what [onBack] says. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WatchKeyboardFirstBackHandler(onBack: () -> Unit) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val imeVisible = LocalWatch.current && WindowInsets.isImeVisible
    BackHandler {
        if (imeVisible) {
            keyboardController?.hide()
        } else {
            onBack()
        }
    }
}

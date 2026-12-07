package moe.shizuku.manager.ui.component

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.ui.theme.LocalWatch

/**
 * A round watch shows a circle of a square window; these insets keep a bar's ends inside it while its surface stays
 * full width.
 */
@Composable
fun watchTopAppBarInsets(): WindowInsets =
    if (LocalWatch.current) {
        // 56dp clears the curve at the height of the icon row, which 24dp moves down to where the circle is wide
        // enough.
        WindowInsets(56.dp, 24.dp, 56.dp, 0.dp)
    } else {
        WindowInsets(0.dp, 0.dp, 0.dp, 0.dp)
    }

/** Read outside the dialog, whose own window measures itself to its content. */
@Composable
fun watchWindowHeight(): Dp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }

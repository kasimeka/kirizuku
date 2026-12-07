package moe.shizuku.manager.ui.component

import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ui.theme.LocalWatch

@Composable
private fun rememberShowScrollToTop(): Boolean {
    val preferences = ShizukuSettings.getPreferences()
    var show by remember {
        mutableStateOf(preferences.getBoolean(ShizukuSettings.Keys.KEY_SHOW_SCROLL_TO_TOP, true))
    }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ShizukuSettings.Keys.KEY_SHOW_SCROLL_TO_TOP) {
                show = preferences.getBoolean(key, true)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return show
}

/**
 * Shown once the list is scrolled past its top, just above [bottomPadding] (the floating bar); a screen with its own
 * bottom button passes its height as [extraBottom]. Place it in a Box at `Alignment.BottomEnd`.
 */
@Composable
fun ScrollToTopButton(
    listState: LazyListState,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    extraBottom: Dp = 0.dp,
) {
    // The watch's tab pill already sits there, and the button covered the last row.
    if (LocalWatch.current) return
    if (!rememberShowScrollToTop()) return
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val scope = rememberCoroutineScope()

    AnimatedVisibility(
        visible = scrolled,
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
        modifier = modifier,
    ) {
        SmallFloatingActionButton(
            onClick = { scope.launch { listState.animateScrollToItem(0) } },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(end = 16.dp, bottom = bottomPadding + 16.dp + extraBottom),
        ) {
            Icon(
                Icons.Filled.ArrowUpward,
                contentDescription = stringResource(R.string.scroll_to_top),
            )
        }
    }
}

/** For a `verticalScroll` screen, which has an offset rather than items. */
@Composable
fun ScrollToTopButton(
    scrollState: ScrollState,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    extraBottom: Dp = 0.dp,
) {
    if (LocalWatch.current) return
    if (!rememberShowScrollToTop()) return
    val scrolled by remember { derivedStateOf { scrollState.value > 0 } }
    val scope = rememberCoroutineScope()

    AnimatedVisibility(
        visible = scrolled,
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
        modifier = modifier,
    ) {
        SmallFloatingActionButton(
            onClick = { scope.launch { scrollState.animateScrollTo(0) } },
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(end = 16.dp, bottom = bottomPadding + 16.dp + extraBottom),
        ) {
            Icon(
                Icons.Filled.ArrowUpward,
                contentDescription = stringResource(R.string.scroll_to_top),
            )
        }
    }
}

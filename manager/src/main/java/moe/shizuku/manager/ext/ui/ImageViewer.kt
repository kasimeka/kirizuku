package moe.shizuku.manager.ext.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.files.Thumbnails
import moe.shizuku.manager.ui.component.IconAction

private const val ZOOM_MAX = 8f
private const val ZOOM_ON_DOUBLE_TAP = 3f

/** How a picture lies in its page: [scale] of 1 shows all of it. */
internal data class Zoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    /** Keeps what is at [around], measured from the middle of the page, in place, and the page covered. */
    fun by(change: Float, pan: Offset, around: Offset, page: Size): Zoom {
        val next = (scale * change).coerceIn(1f, ZOOM_MAX)
        val moved = around - (around - offset) * (next / scale) + pan
        val reachX = page.width * (next - 1) / 2
        val reachY = page.height * (next - 1) / 2
        return Zoom(next, Offset(moved.x.coerceIn(-reachX, reachX), moved.y.coerceIn(-reachY, reachY)))
    }
}

/** A window of its own, so that it also covers the bars of the system; Back closes it. */
@Composable
internal fun ImageViewer(viewer: UiImageViewer, onClick: (String) -> Unit, onChange: (String, LuaValue) -> Unit) {
    val close = { onClick("${viewer.id}:close") }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let {
                WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = false
            }
        }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Pictures(viewer, onChange)
                Row(
                    modifier = Modifier.fillMaxWidth().background(BAR_COLOR).safeDrawingPadding().padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconAction(Icons.Filled.Close, stringResource(R.string.manage_selection_close), onClick = close)
                    Text(
                        viewer.pictures[viewer.index].title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    viewer.actions.forEach { action ->
                        IconAction(IconRegistry.resolve(action.icon), action.label, enabled = action.enabled) {
                            onClick(action.id)
                        }
                    }
                }
            }
        }
    }
}

private val BAR_COLOR = Color.Black.copy(alpha = 0.6f)

@Composable
private fun Pictures(viewer: UiImageViewer, onChange: (String, LuaValue) -> Unit) {
    val pager = rememberPagerState(initialPage = viewer.index) { viewer.pictures.size }
    var isZoomed by remember { mutableStateOf(false) }
    LaunchedEffect(viewer.index) { if (pager.settledPage != viewer.index) pager.scrollToPage(viewer.index) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { onChange(viewer.id, LuaValue.of(it + 1)) }
    }
    HorizontalPager(
        state = pager,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = !isZoomed,
        key = { viewer.pictures.getOrNull(it)?.source ?: it },
    ) { page ->
        viewer.pictures.getOrNull(page)?.let { picture ->
            ZoomablePicture(picture, isShown = pager.settledPage == page) { isZoomed = it }
        }
    }
}

@Composable
private fun ZoomablePicture(picture: UiPicture, isShown: Boolean, onZoomed: (Boolean) -> Unit) {
    var zoom by remember { mutableStateOf(Zoom()) }
    var page by remember { mutableStateOf(Size.Zero) }
    val show = { next: Zoom ->
        zoom = next
        onZoomed(next.scale > 1f)
    }
    LaunchedEffect(isShown) { if (!isShown) zoom = Zoom() else onZoomed(zoom.scale > 1f) }
    val transform = rememberTransformableState { centroid, change, pan, _ ->
        show(zoom.by(change, pan, centroid - Offset(page.width, page.height) / 2f, page))
    }
    Box(
        modifier =
            Modifier.fillMaxSize()
                .onSizeChanged { page = it.toSize() }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { at ->
                            val around = at - Offset(size.width / 2f, size.height / 2f)
                            show(
                                if (zoom.scale > 1f) Zoom()
                                else zoom.by(ZOOM_ON_DOUBLE_TAP, Offset.Zero, around, size.toSize())
                            )
                        }
                    )
                }
                // One finger turns the page until there is more of the picture to see.
                .transformable(transform, canPan = { zoom.scale > 1f }),
        contentAlignment = Alignment.Center,
    ) {
        when (val result = largePicture(picture.source)) {
            null -> CircularProgressIndicator(color = LocalContentColor.current)
            Thumbnails.Result.None -> Text(stringResource(R.string.image_viewer_no_picture))
            is Thumbnails.Result.Picture ->
                Image(
                    bitmap = result.bitmap,
                    contentDescription = picture.title,
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier.fillMaxSize().graphicsLayer {
                            scaleX = zoom.scale
                            scaleY = zoom.scale
                            translationX = zoom.offset.x
                            translationY = zoom.offset.y
                        },
                )
        }
    }
}

/** Null until it is read. */
@Composable
private fun largePicture(named: String): Thumbnails.Result? {
    val source = LocalPictureSource.current(named) ?: return Thumbnails.Result.None
    val resolver = LocalContext.current.contentResolver
    val result by produceState<Thumbnails.Result?>(null, source) { value = Thumbnails.loadLarge(resolver, source) }
    return result
}

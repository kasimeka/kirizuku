package moe.shizuku.manager.ui.component

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import moe.shizuku.manager.ui.theme.LocalTelevision

/**
 * On a TV the field takes focus only once chosen with OK, since the TV keyboard shows for any focused field and would
 * cover the page as the D-pad walks past; up, down or back leave it. Pass the field's shape for the focus outline.
 */
@Composable
fun Modifier.televisionTextInput(shape: Shape = RectangleShape): Modifier {
    if (!LocalTelevision.current) return this

    val focusManager = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    val item = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    LaunchedEffect(editing) {
        // A disabled field cannot take focus, so there is no editing to be in.
        if (editing && !field.requestFocus()) editing = false
    }
    // The back callback, not the key: predictive back sends no key from Android 13. Registered after the rail's, so
    // asked first.
    BackHandler(enabled = editing) {
        editing = false
        item.requestFocus()
    }
    return this.clip(shape)
        .televisionFocusShape(shape, includeDescendants = true)
        .focusRequester(item)
        .clickable { editing = true }
        .onPreviewKeyEvent { event ->
            if (!editing || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
                Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                else -> false
            }
        }
        .onFocusChanged { if (editing && !it.isFocused) editing = false }
        .focusProperties { canFocus = editing }
        .focusRequester(field)
}

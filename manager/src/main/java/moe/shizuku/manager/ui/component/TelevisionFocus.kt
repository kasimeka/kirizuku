package moe.shizuku.manager.ui.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusTargetModifierNode
import androidx.compose.ui.focus.Focusability
import androidx.compose.ui.focus.getFocusedRect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.ui.theme.LocalTelevision

private val OutlineGap = 4.dp
private val OutlineWidth = 3.dp

/** At or under this height an item with no shape of its own is drawn as a pill. */
private val PillMaxHeight = 64.dp

/** Kept for the item that last took focus, so one losing focus after the next gained it does not wipe its word. */
private class FocusOutline {
    var shape by mutableStateOf<Shape?>(null)
    var hidden by mutableStateOf(false)
    var owner: Any? = null
}

private val LocalFocusOutline = staticCompositionLocalOf<FocusOutline?> { null }

/**
 * An outline around whatever is focused inside [content], on a TV: a remote's focus is the only cursor, and a shape
 * reads where a state-layer shade does not. Drawn once for the screen from the bounds the focused item reports; an item
 * can set its shape with [televisionFocusShape], else short items get a pill and tall ones the card corner.
 */
@Composable
fun TelevisionFocusOutline(content: @Composable () -> Unit) {
    if (!LocalTelevision.current) {
        content()
        return
    }

    val state = remember { FocusOutline() }
    val color = MaterialTheme.colorScheme.primary
    val cardShape = MaterialTheme.shapes.large

    Box(modifier = Modifier.fillMaxSize().then(FocusOutlineElement(state, color, cardShape))) {
        CompositionLocalProvider(LocalFocusOutline provides state) {
            content()
        }
    }
}

private data class FocusOutlineElement(
    private val state: FocusOutline,
    private val color: Color,
    private val cardShape: Shape,
) : ModifierNodeElement<FocusOutlineNode>() {
    override fun create(): FocusOutlineNode = FocusOutlineNode(state, color, cardShape)

    override fun update(node: FocusOutlineNode) {
        node.state = state
        node.color = color
        node.cardShape = cardShape
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "televisionFocusOutline"
    }
}

private class FocusOutlineNode(
    var state: FocusOutline,
    var color: Color,
    var cardShape: Shape,
) : DelegatingNode(), DrawModifierNode {
    private val focusTarget = delegate(FocusTargetModifierNode(Focusability.Never) { _, _ -> invalidateDraw() })

    override fun ContentDrawScope.draw() {
        drawContent()
        if (state.hidden) return
        val bounds = focusTarget.getFocusedRect() ?: return
        if (bounds.isEmpty) return
        val shape = state.shape ?: if (bounds.height <= PillMaxHeight.toPx()) null else cardShape
        drawFocusOutline(bounds, shape, color)
    }
}

private fun DrawScope.drawFocusOutline(bounds: Rect, shape: Shape?, color: Color) {
    val gap = OutlineGap.toPx()
    val outer = bounds.inflate(gap)
    val stroke = Stroke(width = OutlineWidth.toPx())
    when (shape) {
        null ->
            drawRoundRect(
                color = color,
                topLeft = outer.topLeft,
                size = outer.size,
                cornerRadius = CornerRadius(outer.height / 2f),
                style = stroke,
            )
        is CornerBasedShape -> {
            // Each corner plus the gap, so the outline does not pinch at the corners.
            fun corner(size: CornerSize) = CornerRadius(size.toPx(bounds.size, this) + gap)
            val path =
                Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = outer,
                            topLeft = corner(shape.topStart),
                            topRight = corner(shape.topEnd),
                            bottomRight = corner(shape.bottomEnd),
                            bottomLeft = corner(shape.bottomStart),
                        )
                    )
                }
            drawPath(path, color, style = stroke)
        }
        else -> {
            val path =
                Path().apply {
                    addOutline(shape.createOutline(outer.size, layoutDirection, this@drawFocusOutline))
                    translate(outer.topLeft)
                }
            drawPath(path, color, style = stroke)
        }
    }
}

/**
 * The shape the TV focus outline follows for this item, or `null` for none (full-width rows, the tab rail). For this
 * item only, unless [includeDescendants], for a wrapper that hands focus to a child such as a text field. Put it
 * directly before the item's clickable.
 */
@Composable
fun Modifier.televisionFocusShape(shape: Shape?, includeDescendants: Boolean = false): Modifier {
    val state = LocalFocusOutline.current ?: return this
    val token = remember { Any() }
    return onFocusChanged {
        if (if (includeDescendants) it.hasFocus else it.isFocused) {
            state.owner = token
            state.shape = shape
            state.hidden = shape == null
        } else if (state.owner === token) {
            state.owner = null
            state.shape = null
            state.hidden = false
        }
    }
}

/** A remote only scrolls to things that take focus, so read-only rows have to take it on a TV. */
@Composable
fun Modifier.televisionFocusableRow(): Modifier {
    if (!LocalTelevision.current) return this
    val interactions = remember { MutableInteractionSource() }
    return this.focusable(interactionSource = interactions).indication(interactions, ripple())
}

/**
 * On a TV, right moves focus into the controls inside a card that is itself clickable, which a remote could not reach
 * otherwise; back leaves. Put it before the card's clickable.
 */
@Composable
fun Modifier.televisionEnterOnRight(): Modifier {
    if (!LocalTelevision.current) return this
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    return this.onPreviewKeyEvent { event ->
            focused &&
                event.type == KeyEventType.KeyDown &&
                event.key == Key.DirectionRight &&
                focusManager.moveFocus(FocusDirection.Enter)
        }
        .onFocusChanged { focused = it.isFocused }
}

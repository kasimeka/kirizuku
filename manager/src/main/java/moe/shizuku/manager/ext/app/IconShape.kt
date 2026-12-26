package moe.shizuku.manager.ext.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import java.io.ByteArrayOutputStream

/** An adaptive icon's 108 dp at xxxhdpi. */
private const val LAYER_PX = 432

/** 52 dp of them, inside the 66 dp that no launcher's mask cuts. */
private const val GLYPH_PX = 208f

/** The Material icon in white on nothing, for the icon's own colour to be laid over it. */
internal fun iconShapePng(icon: ImageVector): ByteArray {
    val bitmap = createBitmap(LAYER_PX, LAYER_PX)
    val margin = (LAYER_PX - GLYPH_PX) / 2
    Canvas(bitmap).withTranslation(margin, margin) {
        scale(GLYPH_PX / icon.viewportWidth, GLYPH_PX / icon.viewportHeight)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        icon.root.paths().forEach { path ->
            val outline = path.pathData.toPath().apply { fillType = path.pathFillType }
            drawPath(outline.asAndroidPath(), paint)
        }
    }
    return ByteArrayOutputStream().use {
        val _ = bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        it.toByteArray()
    }
}

private fun VectorGroup.paths(): List<VectorPath> = flatMap { node ->
    when (node) {
        is VectorGroup -> node.paths()
        is VectorPath -> listOf(node)
    }
}

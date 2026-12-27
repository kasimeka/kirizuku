package moe.shizuku.manager.ext.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomTest {
    private val page = Size(100f, 200f)

    @Test
    fun `zooming keeps the spot under the fingers in place`() {
        val zoomed = Zoom().by(2f, Offset.Zero, around = Offset(10f, 20f), page)
        assertEquals(Zoom(2f, Offset(-10f, -20f)), zoomed)
    }

    @Test
    fun `the picture never leaves the edge of the page`() {
        assertEquals(Zoom(2f, Offset(50f, -100f)), Zoom().by(2f, Offset(999f, -999f), Offset.Zero, page))
        assertEquals(1f, Zoom(2f).by(0.1f, Offset.Zero, Offset.Zero, page).scale)
    }
}

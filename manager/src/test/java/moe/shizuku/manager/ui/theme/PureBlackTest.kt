package moe.shizuku.manager.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** On black, cards are told from the page by their outline alone (WCAG asks 3:1 of it). */
class PureBlackTest {
    private fun contrastOnBlack(color: Color): Float = (color.luminance() + 0.05f) / 0.05f

    @Test
    fun `outlines can be seen on pure black`() {
        val black = darkColorScheme().pureBlack()
        listOf(black.outline, black.outlineVariant).forEach {
            assertTrue("$it: ${contrastOnBlack(it)}", contrastOnBlack(it) >= 3f)
        }
    }
}

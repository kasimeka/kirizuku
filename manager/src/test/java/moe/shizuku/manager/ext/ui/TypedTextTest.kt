package moe.shizuku.manager.ext.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TypedTextTest {
    /** What the extension was told by the time [steps] are over, and in the end. */
    private fun told(steps: suspend CoroutineScope.(TypedText, MutableList<String>) -> Unit): Pair<String, String> =
        runBlocking {
            val told = mutableListOf<String>()
            val typed = TypedText(this) { id, text -> told += "$id=$text" }
            steps(typed, told)
            val atOnce = told.joinToString()
            delay(400)
            atOnce to told.joinToString()
        }

    private fun TypedText.word(id: String, word: String) = word.indices.forEach { type(id, word.substring(0..it)) {} }

    @Test
    fun `a word is told once, when the typing pauses`() {
        assertEquals("" to "search=word", told { typed, _ -> typed.word("search", "word") })
    }

    @Test
    fun `what the user does next comes after the text, which is not told again`() {
        val expected = "search=word, click"
        assertEquals(
            expected to expected,
            told { typed, told ->
                typed.word("search", "word")
                typed.flush()
                told += "click"
            },
        )
    }

    @Test
    fun `an emptied field is told at once, without what was in it`() {
        assertEquals(
            "search=" to "search=",
            told { typed, _ ->
                typed.word("search", "word")
                typed.type("search", "") {}
            },
        )
    }

    @Test
    fun `text in another field does not replace it`() {
        assertEquals(
            "a=word" to "a=word, b=other",
            told { typed, _ ->
                typed.word("a", "word")
                typed.word("b", "other")
            },
        )
    }
}

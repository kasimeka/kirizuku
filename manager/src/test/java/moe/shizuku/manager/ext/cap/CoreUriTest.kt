package moe.shizuku.manager.ext.cap

import android.content.ContentResolver
import android.content.ContextWrapper
import moe.shizuku.manager.ext.api.PickedUris
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** This app may open its own settings and what other apps shared with it; an extension only what the user picked. */
class CoreUriTest {
    private var opened = 0

    private val core =
        AppCoreFunctions(
            object : ContextWrapper(null) {
                override fun getContentResolver(): ContentResolver {
                    opened += 1
                    error("no documents here")
                }
            }
        )

    private fun checkOpened(uri: String, method: String, expected: Int) {
        opened = 0
        val picked = PickedUris().apply { add(listOf("content://picked/1")) }
        val context = CallContext(requireNotNull(ExtensionId.parse("demo")), emptySet(), picked)
        val _ = core.invoke(context, method, LuaValue.map("uri" to LuaValue.of(uri), "text" to LuaValue.of("x")))
        assertEquals("$method $uri", expected, opened)
    }

    @Test
    fun `a document that nobody picked is not opened`() {
        for (method in listOf("read_uri", "write_uri")) {
            checkOpened("content://moe.shizuku.manager.files/data", method, expected = 0)
            checkOpened("file:///data/data/moe.shizuku.manager/shared_prefs/grants.xml", method, expected = 0)
        }
    }

    @Test
    fun `a picked document is opened`() {
        for (method in listOf("read_uri", "write_uri")) checkOpened("content://picked/1", method, expected = 1)
    }
}

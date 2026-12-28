package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import moe.shizuku.manager.FakePreferences
import moe.shizuku.manager.ext.manifest.ExtensionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionPrefsTest {
    @get:Rule val folder = TemporaryFolder()

    private val app =
        object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = folder.root

            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = FakePreferences()
        }

    @Test
    fun `a value that could not be written is not read either`() {
        val id = requireNotNull(ExtensionId.parse("full-disk"))
        val prefs = ExtensionPrefs(app)
        fun set(value: String) = prefs.use(id) { prefs.save(id, it.put("key", value)) }
        assertTrue(set("old"))
        val dir = requireNotNull(ExtensionPrefs.dataDir(app, id))
        assertTrue(dir.setWritable(false))

        val _ = assertThrows(IOException::class.java) { set("new") }

        assertTrue(dir.setWritable(true))
        assertEquals("old", prefs.use(id) { it.getString("key") })
    }
}

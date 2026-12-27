package moe.shizuku.manager.settings

import java.io.File
import moe.shizuku.manager.storage.PreferenceValue
import moe.shizuku.manager.storage.ReadOutcome
import moe.shizuku.manager.storage.Refusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LegacyBackupTest {
    private fun read(text: String) = LegacyBackup.read(text.byteInputStream(), File("unused"))

    private fun preferences(text: String) =
        (read(text) as ReadOutcome.Ok).backup.preferences.mapKeys { (item, _) -> item.name }

    @Test
    fun `a backup of 2_5 gives its settings and lists, without what was true only then`() {
        val read =
            preferences(
                """{"format":"kirizuku-settings","version":1,"settings":{
                    "watchdog":{"type":"boolean","value":true},
                    "rotation_applied":{"type":"string","value":"app=PORTRAIT"}},
                    "accessibility":{"pinned":{"type":"string","value":"a/b"}},
                    "bookmarks":{"bookmarks":{"type":"string","value":"[]"}},"autostart":["a.b"]}"""
            )
        assertEquals(mapOf("watchdog" to PreferenceValue.Bool(true)), read["settings"])
        assertEquals(mapOf("pinned" to PreferenceValue.Text("a/b")), read["accessibility_keep_alive"])
        assertEquals(mapOf("bookmarks" to PreferenceValue.Text("[]")), read["shell_bookmarks"])
    }

    @Test
    fun `a backup without bookmarks leaves them alone, and one without locks clears them`() {
        val read = preferences("""{"format":"shizuku-next-settings","version":1,"settings":{}}""")
        assertNull(read["shell_bookmarks"])
        assertEquals(emptyMap<String, PreferenceValue>(), read["accessibility_keep_alive"])
    }

    @Test
    fun `other files are told apart`() {
        assertNull(read("PK"))
        assertEquals(ReadOutcome.Refused(Refusal.NOT_A_BACKUP), read("{}"))
        assertEquals(ReadOutcome.Refused(Refusal.DAMAGED), read("""{"format":"kirizuku-settings","""))
    }
}

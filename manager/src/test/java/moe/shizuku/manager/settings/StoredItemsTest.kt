package moe.shizuku.manager.settings

import java.io.File
import moe.shizuku.manager.ext.settings.STORED_SETTING_HOLDS
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredFiles
import moe.shizuku.manager.storage.StoredItem
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.StoredValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lint rule makes each feature declare what it stores; this holds the declarations against the backup's list. */
class StoredItemsTest {
    private val declaration = Regex("= *\\n? *Stored(?:Preferences|Files|Value)\\(\\s*\"([^\"$]+)\"")

    @Test
    fun `every declaration in the app is in the list that backups are made from`() {
        val declared =
            File("src/main/java")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .flatMap { file -> declaration.findAll(file.readText()).map { it.groupValues[1] } }
                .toSet()
        assertTrue("found only $declared", "shell_history" in declared && "adb_key" in declared)
        assertEquals(emptySet<String>(), declared - STORED_ITEMS.mapTo(mutableSetOf(), StoredItem::name))
    }

    @Test
    fun `no two items share a place in a backup`() {
        val places = STORED_ITEMS.map {
            when (it) {
                is StoredPreferences -> "preferences"
                is StoredFiles -> "files"
                is StoredValue -> "value"
            } to it.name
        }
        assertEquals(places.distinct(), places)
    }

    @Test
    fun `whoever takes over on this phone is told what to put back, and a file never is`() {
        val held =
            listOf(
                "rotation_base",
                "rotation_applied",
                "force_dark_applied",
                "force_dark_saved_night_mode",
                "activities_assistant_backup",
            )
        val keeping = held.associateWith(STORED_SETTINGS::keeping) + ("hold" to STORED_SETTING_HOLDS.keeping("a"))
        assertEquals(keeping.mapValues { Keeping.PRIVATE }, keeping)
    }
}

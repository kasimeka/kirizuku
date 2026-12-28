package moe.shizuku.manager.storage

import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import moe.shizuku.manager.FakePreferences
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val SETTINGS =
    StoredPreferences(
        "settings",
        Area.DEVICE,
        listOf(
            KeyRule.Keys(setOf("last_port"), Keeping.MOMENTARY),
            KeyRule.Prefix("originals_", Keeping.MOMENTARY),
        ),
    )
private val EXTENSIONS = StoredFiles("extensions", Area.CREDENTIAL, Keeping.KEPT)
private val LOG = StoredFiles("log.jsonl", Area.DEVICE, Keeping.KEPT)
private val SIGNING_KEY = StoredFiles("signing-key", Area.CREDENTIAL, Keeping.MOMENTARY)

/**
 * Backups go from one [Install] to another, as between two apps; what arrived is read from the second one's storage.
 */
class BackupArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private inner class Install : AppFiles {
        private val root = folder.newFolder()
        private val preferences = mutableMapOf<String, FakePreferences>()
        var key: ByteArray? = null
        val archive =
            BackupArchive(
                listOf(
                    SETTINGS,
                    EXTENSIONS,
                    LOG,
                    SIGNING_KEY,
                    StoredValue(
                        "adb_key",
                        Keeping.PRIVATE,
                        { key },
                        {
                            key = it.takeIf { it.size > 1 }
                            key != null
                        },
                    ),
                ),
                this,
            )

        override fun preferences(name: String, area: Area): SharedPreferences =
            preferences.getOrPut("$area/$name", ::FakePreferences)

        override fun root(area: Area) = File(root, area.name).apply { mkdirs() }

        val settings
            get() = (preferences("settings", Area.DEVICE) as FakePreferences).values

        fun file(item: StoredFiles, path: String = "") = File(File(root(item.area), item.name), path)

        fun put(item: StoredFiles, path: String, text: String) =
            file(item, path).run {
                parentFile?.mkdirs()
                writeText(text)
            }

        fun backup(to: Destination = Destination.FILE): ByteArray =
            ByteArrayOutputStream().also { archive.write(it, to, "3.0.0") }.toByteArray()

        fun read(bytes: ByteArray, from: Destination = Destination.FILE) =
            archive.read(ByteArrayInputStream(bytes), from, staging)

        val staging
            get() = File(root, "staging")

        fun restore(bytes: ByteArray, from: Destination = Destination.FILE): Receipt =
            archive.restore((read(bytes, from) as ReadOutcome.Ok).backup)

        fun everything() =
            settings.toMap() to
                root.walkTopDown().filter(File::isFile).associate { it.relativeTo(root).path to it.readText() }
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use { zip ->
                    entries.forEach { (name, text) ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(text.encodeToByteArray())
                    }
                }
            }
            .toByteArray()

    private val end = "end" to ""
    private val index = "backup.json" to """{"format":"kirizuku-backup","version":2}"""

    @Test
    fun `a backup is read to its very end, as the other app is still writing it`() {
        val old = Install()
        // More than one buffer of the zip's own index.
        repeat(1_000) { old.put(EXTENSIONS, "files/$it.lua", "") }
        val input = ByteArrayInputStream(old.backup())

        val outcome = Install().run { archive.read(input, Destination.FILE, staging) }

        assertTrue(outcome is ReadOutcome.Ok)
        assertEquals(0, input.available())
    }

    @Test
    fun `every type of value and every file arrives, in place of what was there`() {
        val old = Install()
        old.settings +=
            mapOf("on" to true, "name" to "ورد", "port" to 5555, "since" to (1L shl 40), "scale" to 1.5f) +
                ("apps" to setOf("a", "b"))
        old.put(EXTENSIONS, "files/src/main.lua", "return 1")
        old.file(LOG).writeText("one\n")
        val new = Install()
        new.settings["only here"] = "gone after"
        new.put(EXTENSIONS, "other/init.lua", "gone after")

        val receipt = new.restore(old.backup())

        assertEquals(Receipt(setOf("extensions", "log.jsonl", "settings"), emptySet()), receipt)
        assertEquals(old.settings, new.settings)
        assertEquals("return 1", new.file(EXTENSIONS, "files/src/main.lua").readText())
        assertFalse(new.file(EXTENSIONS, "other").exists())
        assertEquals("one\n", new.file(LOG).readText())
        assertFalse(new.staging.exists())
    }

    @Test
    fun `what is true only here neither leaves nor is overwritten`() {
        val old = Install()
        old.settings += mapOf("last_port" to 1, "originals_adb" to "1", "theme" to "dark")
        old.file(SIGNING_KEY).writeText("old key")
        val new = Install()
        new.settings += mapOf("last_port" to 2)
        new.file(SIGNING_KEY).writeText("new key")

        val bytes = old.backup(Destination.SAME_SIGNER)
        val _ = new.restore(bytes, Destination.SAME_SIGNER)

        assertEquals(mapOf("last_port" to 2, "theme" to "dark"), new.settings)
        assertEquals("new key", new.file(SIGNING_KEY).readText())
        val unpacked =
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                generateSequence { zip.nextEntry }.joinToString { it.name + zip.readBytes().decodeToString() }
            }
        assertTrue("dark" in unpacked)
        assertFalse("last_port" in unpacked || "originals_adb" in unpacked || "old key" in unpacked)
    }

    @Test
    fun `a private value goes to the same signer only, and is not taken from a file`() {
        val old = Install().apply { key = byteArrayOf(1, 2) }

        val fromFile = Install()
        assertFalse("adb_key" in fromFile.restore(old.backup()).restored)
        assertNull(fromFile.key)

        val forged = Install()
        val _ = forged.restore(old.backup(Destination.SAME_SIGNER), Destination.FILE)
        assertNull(forged.key)

        val handed = Install()
        assertTrue("adb_key" in handed.restore(old.backup(Destination.SAME_SIGNER), Destination.SAME_SIGNER).restored)
        assertArrayEquals(byteArrayOf(1, 2), handed.key)
    }

    @Test
    fun `the receipt names what was not taken`() {
        val old = Install().apply { key = byteArrayOf(1) }
        val receipt = Install().restore(old.backup(Destination.SAME_SIGNER), Destination.SAME_SIGNER)
        assertEquals(setOf("adb_key"), receipt.failed)
    }

    @Test
    fun `an empty folder empties the other, and one the backup lacks is left alone`() {
        val new = Install()
        new.put(EXTENSIONS, "mine/init.lua", "x")
        val _ = new.restore(zip(index, end))
        assertTrue(new.file(EXTENSIONS, "mine/init.lua").exists())

        val _ = new.restore(Install().backup())
        assertFalse(new.file(EXTENSIONS, "mine").exists())
    }

    @Test
    fun `an extension being installed is not backed up`() {
        val old = Install()
        old.put(EXTENSIONS, ".installing-files/init.lua", "half")
        old.put(EXTENSIONS, "files/init.lua", "whole")
        val new = Install()
        val _ = new.restore(old.backup())
        assertEquals(listOf("files"), new.file(EXTENSIONS).list()?.toList())
    }

    @Test
    fun `an archive that is not in order is refused and changes nothing`() {
        val good = Install().apply { settings["theme"] = "dark" }.backup()
        val cases =
            listOf(
                "not a zip" to "hello".encodeToByteArray() to Refusal.NOT_A_BACKUP,
                "another zip" to zip("readme.txt" to "hi") to Refusal.NOT_A_BACKUP,
                "of a newer app" to
                    zip("backup.json" to """{"format":"kirizuku-backup","version":3}""") to
                    Refusal.TOO_NEW,
                "a path that leads out" to zip(index, "files/extensions/../../../evil" to "x", end) to Refusal.DAMAGED,
                "a value of no type" to
                    zip(index, "preferences/settings.json" to """{"a":{"type":"x"}}""", end) to
                    Refusal.DAMAGED,
                "cut between two entries" to zip(index, "preferences/settings.json" to "{}") to Refusal.DAMAGED,
                "cut short" to good.copyOf(good.size / 2) to Refusal.DAMAGED,
                "too many entries" to
                    zip(index, *Array(BackupArchive.ENTRIES_MAX) { "files/extensions/$it" to "" }) to
                    Refusal.TOO_LARGE,
            )
        cases.forEach { (case, expected) ->
            val (name, bytes) = case
            val install = Install()
            install.settings["theme"] = "light"
            install.put(EXTENSIONS, "mine/init.lua", "x")
            val before = install.everything()
            assertEquals(name, ReadOutcome.Refused(expected), install.read(bytes))
            assertEquals(name, before, install.everything())
        }
    }

    @Test
    fun `what is too large to read back is not written, and refused when another app wrote it`() {
        val from = Install()
        from.put(EXTENSIONS, "a.lua", "12345")
        val exact = BackupArchive(listOf(EXTENSIONS), from, unpackedBytesMax = 5)
        val short = BackupArchive(listOf(EXTENSIONS), from, unpackedBytesMax = 4)
        exact.write(ByteArrayOutputStream(), Destination.FILE, "3.0.0")
        assertThrows(IOException::class.java) { short.write(ByteArrayOutputStream(), Destination.FILE, "3.0.0") }

        val read = short.read(ByteArrayInputStream(from.backup()), Destination.FILE, from.staging)

        assertEquals(ReadOutcome.Refused(Refusal.TOO_LARGE), read)
        assertFalse(from.staging.exists())
    }

    @Test
    fun `what has nothing to say is not carried`() {
        val install = Install()
        install.settings["last_port"] = 1
        assertFalse("settings" in install.archive.carried(Destination.SAME_SIGNER))

        install.settings["theme"] = "dark"
        assertTrue("settings" in install.archive.carried(Destination.SAME_SIGNER))
    }

    /** Neither moved nor read from where it was unpacked, as when the shared storage is full. */
    private fun Install.restoreWhatCannotArrive(bytes: ByteArray): Receipt {
        val backup = (read(bytes) as ReadOutcome.Ok).backup
        val unpacked = File(staging, "files")
        val file = File(unpacked, "extensions/theirs/init.lua")
        assertTrue(file.setReadable(false))
        assertTrue(unpacked.setWritable(false))
        return try {
            archive.restore(backup)
        } finally {
            val _ = unpacked.setWritable(true)
            staging.deleteRecursively()
        }
    }

    @Test
    fun `files that cannot be replaced stay as they were, and the receipt says so`() {
        val old = Install().apply { put(EXTENSIONS, "theirs/init.lua", "new") }
        val new = Install().apply { put(EXTENSIONS, "mine/init.lua", "old") }

        val receipt = new.restoreWhatCannotArrive(old.backup())

        assertEquals(setOf("extensions"), receipt.failed)
        assertEquals("old", new.file(EXTENSIONS, "mine/init.lua").readText())
        assertFalse(new.file(EXTENSIONS, "theirs").exists())
    }

    @Test
    fun `what a restore that was cut short had moved away comes back`() {
        val old = Install().apply { put(EXTENSIONS, "theirs/init.lua", "new") }
        val new = Install().apply { put(EXTENSIONS, "mine/init.lua", "old") }
        val files = new.file(EXTENSIONS)
        assertTrue(files.renameTo(File(files.parentFile, ".old-extensions")))

        val _ = new.restoreWhatCannotArrive(old.backup())

        assertEquals("old", new.file(EXTENSIONS, "mine/init.lua").readText())
    }

    @Test
    fun `an entry too large for the memory is neither written nor read`() {
        val from = Install().apply { settings["note"] = "x".repeat(1_000) }
        val small = BackupArchive(listOf(SETTINGS), from, wholeBytesMax = 500)
        assertThrows(IOException::class.java) { small.write(ByteArrayOutputStream(), Destination.FILE, "3.0.0") }

        val read = small.read(ByteArrayInputStream(from.backup()), Destination.FILE, from.staging)

        assertEquals(ReadOutcome.Refused(Refusal.TOO_LARGE), read)
    }
}

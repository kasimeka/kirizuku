package moe.shizuku.manager.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FsPathTest {
    @Test
    fun fromBytesPreservesInvalidUtf8AndReplacesForDisplay() {
        val raw = byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())
        val parsed = FsPath.fromBytes(raw)
        assertArrayEquals(raw, parsed.raw)
        assertEquals("a\uFFFDb", parsed.display)
    }

    @Test
    fun parentOfHandlesRootAndNestedPaths() {
        assertNull(FsPath.parentOf("/"))
        assertNull(FsPath.parentOf(""))
        assertEquals("/", FsPath.parentOf("/sdcard"))
        assertEquals("/", FsPath.parentOf("/sdcard/"))
        assertEquals("/sdcard/Android", FsPath.parentOf("/sdcard/Android/data"))
    }

    @Test
    fun joinAndNormalizeHandleSlashesAndDots() {
        assertEquals("/sdcard/file.txt", FsPath.join("/sdcard", "file.txt"))
        assertEquals("/sdcard/file.txt", FsPath.join("/sdcard/", "/file.txt"))
        assertEquals("/a/c", FsPath.normalize("/a/b/../c/./"))
        assertEquals("/", FsPath.normalize("/../.."))
    }

    @Test
    fun extensionAndArchiveDetectionHandleCompoundExtensions() {
        assertEquals("tar.gz", FsPath.extensionOf("backup.TAR.GZ"))
        assertEquals("apk", FsPath.extensionOf("app.apk"))
        assertEquals("", FsPath.extensionOf(".hidden"))
        assertTrue(FsPath.isArchiveName("bundle.apks"))
        assertTrue(FsPath.isArchiveName("logs.tar.gz"))
        assertFalse(FsPath.isArchiveName("notes.txt"))
    }
}

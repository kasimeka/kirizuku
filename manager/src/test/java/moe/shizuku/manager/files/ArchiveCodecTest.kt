package moe.shizuku.manager.files

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveCodecTest {
    private fun write(output: OutputStream, format: ArchiveCodec.Format, files: List<Pair<String, ByteArray>>) {
        val content = files.toMap()
        val sources = files.map { (path, bytes) -> ArchiveCodec.Source(path, path, bytes.size.toLong(), 0L) }
        ArchiveCodec.write(output, format, sources) { source, sink ->
            sink.write(content.getValue(source.path))
            true
        }
    }

    @Test
    fun zipAndTarGzRoundTripPreservePathsAndPayloads() {
        val sample = listOf("hello.txt" to "hello world".toByteArray(), "dir/data.bin" to byteArrayOf(1, 2, 3, 4))

        val zipOut = ByteArrayOutputStream()
        write(zipOut, ArchiveCodec.Format.ZIP, sample)
        val zipListed = ArchiveCodec.list(zipOut.toByteArray().inputStream(), ArchiveCodec.Format.ZIP)
        assertEquals(2, zipListed.size)
        assertEquals("hello.txt", zipListed[0].path)

        val extracted = mutableMapOf<String, ByteArray>()
        ArchiveCodec.extract(zipOut.toByteArray().inputStream(), ArchiveCodec.Format.ZIP) { info, stream ->
            extracted[info.path] = stream.readBytes()
        }
        assertArrayEquals(sample[1].second, extracted["dir/data.bin"])

        val tarGzOut = ByteArrayOutputStream()
        write(tarGzOut, ArchiveCodec.Format.TAR_GZ, sample)
        val tarListed = ArchiveCodec.list(tarGzOut.toByteArray().inputStream(), ArchiveCodec.Format.TAR_GZ)
        assertEquals(2, tarListed.size)
        assertEquals("dir/data.bin", tarListed[1].path)

        val tarExtracted = mutableMapOf<String, ByteArray>()
        ArchiveCodec.extract(tarGzOut.toByteArray().inputStream(), ArchiveCodec.Format.TAR_GZ) { info, stream ->
            tarExtracted[info.path] = stream.readBytes()
        }
        assertArrayEquals(sample[0].second, tarExtracted["hello.txt"])
    }

    @Test
    fun isSafeRelativePathRejectsTraversalAndAbsolutePaths() {
        assertTrue(ArchiveCodec.isSafeRelativePath("folder/file.txt"))
        assertFalse(ArchiveCodec.isSafeRelativePath("../evil.txt"))
        assertFalse(ArchiveCodec.isSafeRelativePath("a/../../b"))
        assertFalse(ArchiveCodec.isSafeRelativePath("/etc/passwd"))
        assertFalse(ArchiveCodec.isSafeRelativePath(""))
    }

    @Test
    fun formatFromNameMatchesAllSupportedArchives() {
        assertEquals(ArchiveCodec.Format.TAR_GZ, ArchiveCodec.Format.fromName("backup.TAR.GZ"))
        assertEquals(ArchiveCodec.Format.TAR_GZ, ArchiveCodec.Format.fromName("backup.tgz"))
        assertEquals(ArchiveCodec.Format.APKS, ArchiveCodec.Format.fromName("app.apks"))
        assertEquals(ArchiveCodec.Format.XAPK, ArchiveCodec.Format.fromName("game.xapk"))
        assertEquals(ArchiveCodec.Format.TAR, ArchiveCodec.Format.fromName("logs.tar"))
        assertEquals(ArchiveCodec.Format.ZIP, ArchiveCodec.Format.fromName("files.zip"))
    }

    @Test
    fun `an archive is known by its content, whatever it is called`() {
        fun headOf(format: ArchiveCodec.Format): ByteArray {
            val out = ByteArrayOutputStream()
            write(out, format, listOf("hello.txt" to "hello".toByteArray()))
            return out.toByteArray().copyOf(ArchiveCodec.HEAD_BYTES)
        }
        for (format in listOf(ArchiveCodec.Format.ZIP, ArchiveCodec.Format.TAR, ArchiveCodec.Format.TAR_GZ)) {
            assertEquals(format, ArchiveCodec.Format.fromContent(headOf(format)))
        }
        assertNull(ArchiveCodec.Format.fromContent(ByteArray(ArchiveCodec.HEAD_BYTES)))
        assertNull(ArchiveCodec.Format.fromContent("just a note".toByteArray()))
    }

    @Test
    fun `a gzip that holds no tar is refused`() {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(ByteArray(2 * ArchiveCodec.HEAD_BYTES) { 'a'.code.toByte() }) }
        assertThrows(IOException::class.java) {
            ArchiveCodec.list(out.toByteArray().inputStream(), ArchiveCodec.Format.TAR_GZ)
        }
    }
}

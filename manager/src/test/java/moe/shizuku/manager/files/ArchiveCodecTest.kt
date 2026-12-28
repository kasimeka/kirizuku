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

    private val block = ArchiveCodec.HEAD_BYTES

    /** One entry of a tar as other tools write it, [type] being what no archive of ours holds. */
    private fun tarEntry(name: String, type: Char, content: ByteArray = ByteArray(0), size: String? = null): ByteArray {
        val header = ByteArray(block)
        fun put(at: Int, text: String) = text.toByteArray().copyInto(header, at)
        put(0, name)
        put(124, size ?: content.size.toString(8).padStart(11, '0'))
        header[156] = type.code.toByte()
        put(257, "ustar\u000000")
        put(148, "        ")
        put(148, header.sumOf { it.toInt() and 0xFF }.toString(8).padStart(6, '0') + "\u0000 ")
        return header + content.copyOf((content.size + block - 1) / block * block)
    }

    private fun checkTar(tar: ByteArray, expected: List<Pair<String, String>>) {
        val whole = tar + ByteArray(2 * block)
        val listed = ArchiveCodec.list(whole.inputStream(), ArchiveCodec.Format.TAR)
        val found = mutableListOf<Pair<String, String>>()
        val _ =
            ArchiveCodec.extract(whole.inputStream(), ArchiveCodec.Format.TAR) { info, content ->
                found += info.path to content.readBytes().decodeToString()
            }
        assertEquals(expected, found)
        assertEquals(expected.map { it.first }, listed.map { it.path })
    }

    @Test
    fun `a file whose name is too long for its header keeps the whole name`() {
        val long = "folder/".repeat(20) + "file.txt"
        val pax = " path=$long\n".let { "${it.length + 3}$it" }
        assertEquals(pax.length, pax.substringBefore(' ').toInt())
        val file = tarEntry(long.take(99), '0', "text".toByteArray())
        val next = tarEntry("next.txt", '0', "more".toByteArray())
        val expected = listOf(long to "text", "next.txt" to "more")
        checkTar(tarEntry("././@LongLink", 'L', "$long\u0000".toByteArray()) + file + next, expected)
        checkTar(tarEntry("PaxHeaders/x", 'x', pax.toByteArray()) + file + next, expected)
        checkTar(tarEntry("pax_global_header", 'g', "9 a=b\n".toByteArray()) + file, listOf(long.take(99) to "text"))
    }

    @Test
    fun `a link in a tar is known as one`() {
        val tar = tarEntry("link", '2') + tarEntry("file", '0') + ByteArray(2 * block)
        val listed = ArchiveCodec.list(tar.inputStream(), ArchiveCodec.Format.TAR)
        assertEquals(
            listOf(ArchiveCodec.ArchiveEntryInfo.Kind.OTHER, ArchiveCodec.ArchiveEntryInfo.Kind.FILE),
            listed.map { it.kind },
        )
    }

    @Test
    fun `a name after a value that is no text is read whole`() {
        val long = "folder/".repeat(20) + "file.txt"
        val binary = "14 xattr=".toByteArray() + byteArrayOf(-1, -2, -3, -4) + "\n".toByteArray()
        assertEquals(14, binary.size)
        val name = " path=$long\n".let { "${it.length + 3}$it" }.toByteArray()
        val file = tarEntry(long.take(99), '0', "text".toByteArray())
        checkTar(tarEntry("PaxHeaders/x", 'x', binary + name) + file, listOf(long to "text"))
    }

    @Test
    fun `a file with holes is refused, not unpacked as what the archive holds of it`() {
        val pax = "22 GNU.sparse.major=1\n".toByteArray()
        assertEquals(22, pax.size)
        for (tar in listOf(tarEntry("disk", 'S'), tarEntry("PaxHeaders/x", 'x', pax) + tarEntry("disk", '0'))) {
            assertThrows(IOException::class.java) {
                ArchiveCodec.list((tar + ByteArray(2 * block)).inputStream(), ArchiveCodec.Format.TAR)
            }
        }
    }

    @Test
    fun `a tar whose file has a size that cannot be is refused`() {
        val pax = "11 size=-5\n".toByteArray()
        val tar =
            tarEntry("PaxHeaders/x", 'x', pax) + tarEntry("file", '0', "text".toByteArray()) + ByteArray(2 * block)
        assertThrows(IOException::class.java) { ArchiveCodec.list(tar.inputStream(), ArchiveCodec.Format.TAR) }
        assertThrows(IOException::class.java) {
            ArchiveCodec.extract(tar.inputStream(), ArchiveCodec.Format.TAR) { _, content ->
                val _ = content.readBytes()
            }
        }
    }
}

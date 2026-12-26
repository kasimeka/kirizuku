package moe.shizuku.manager.files

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Pure JDK + streaming ustar tar/tar.gz/zip archive helpers with zip-bomb and path-traversal bounds.
 */
object ArchiveCodec {
    const val ARCHIVE_ENTRIES_MAX = 32_768
    const val ARCHIVE_UNPACKED_BYTES_MAX = 2L * 1024 * 1024 * 1024
    private const val TAR_BLOCK_BYTES = 512
    private const val BUFFER_BYTES = 64 * 1024

    enum class Format(val wire: String) {
        ZIP("zip"),
        APKS("apks"),
        XAPK("xapk"),
        TAR("tar"),
        TAR_GZ("tar_gz"),
        ;

        companion object {
            fun fromName(name: String): Format? {
                val lower = name.lowercase()
                return when {
                    lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> TAR_GZ
                    lower.endsWith(".tar") -> TAR
                    lower.endsWith(".apks") -> APKS
                    lower.endsWith(".xapk") -> XAPK
                    lower.endsWith(".zip") -> ZIP
                    else -> null
                }
            }

            fun fromWire(value: String): Format? = entries.firstOrNull { it.wire == value }
        }
    }

    data class ArchiveEntryInfo(
        val path: String,
        val directory: Boolean,
        val size: Long,
        val modifiedMs: Long,
    )

    fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || path.startsWith("\\")) return false
        return path.split('/', '\\').none { it == ".." }
    }

    @Throws(IOException::class)
    fun list(input: InputStream, format: Format): List<ArchiveEntryInfo> =
        when (format) {
            Format.ZIP, Format.APKS, Format.XAPK -> listZip(input)
            Format.TAR -> listTar(input)
            Format.TAR_GZ -> GZIPInputStream(input).use(::listTar)
        }

    @Throws(IOException::class)
    fun extract(
        input: InputStream,
        format: Format,
        onEntry: (ArchiveEntryInfo, InputStream) -> Unit,
    ): Int =
        when (format) {
            Format.ZIP, Format.APKS, Format.XAPK -> extractZip(input, onEntry)
            Format.TAR -> extractTar(input, onEntry)
            Format.TAR_GZ -> GZIPInputStream(input).use { gz -> extractTar(gz, onEntry) }
        }

    @Throws(IOException::class)
    fun writeZip(output: OutputStream, entries: List<Pair<String, ByteArray>>) {
        ZipOutputStream(output).use { zos ->
            for ((path, data) in entries) {
                require(isSafeRelativePath(path)) { "unsafe archive path: $path" }
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }
        }
    }

    @Throws(IOException::class)
    fun writeTar(output: OutputStream, entries: List<Pair<String, ByteArray>>) {
        val header = ByteArray(TAR_BLOCK_BYTES)
        for ((path, data) in entries) {
            require(isSafeRelativePath(path)) { "unsafe archive path: $path" }
            header.fill(0)
            val nameBytes = path.toByteArray(Charsets.UTF_8)
            require(nameBytes.size <= 100) { "tar entry name too long: $path" }
            nameBytes.copyInto(header, destinationOffset = 0)
            writeOctal(header, 100, 8, if (path.endsWith("/")) 0x1EDL else 0x1A4L)
            writeOctal(header, 108, 8, 0L)
            writeOctal(header, 116, 8, 0L)
            writeOctal(header, 124, 12, data.size.toLong())
            writeOctal(header, 136, 12, 0L)
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = if (path.endsWith("/")) '5'.code.toByte() else '0'.code.toByte()
            "ustar\u0000".toByteArray(Charsets.US_ASCII).copyInto(header, 257)
            "00".toByteArray(Charsets.US_ASCII).copyInto(header, 263)
            var sum = 0
            for (b in header) sum += b.toInt() and 0xFF
            val chk = sum.toString(8).padStart(6, '0')
            chk.toByteArray(Charsets.US_ASCII).copyInto(header, 148)
            header[154] = 0
            header[155] = ' '.code.toByte()
            output.write(header)
            if (data.isNotEmpty()) {
                output.write(data)
                val pad = (TAR_BLOCK_BYTES - (data.size % TAR_BLOCK_BYTES)) % TAR_BLOCK_BYTES
                if (pad > 0) output.write(ByteArray(pad))
            }
        }
        output.write(ByteArray(TAR_BLOCK_BYTES * 2))
    }

    @Throws(IOException::class)
    fun writeTarGz(output: OutputStream, entries: List<Pair<String, ByteArray>>) {
        GZIPOutputStream(output).use { gz -> writeTar(gz, entries) }
    }

    @Throws(IOException::class)
    private fun listZip(input: InputStream): List<ArchiveEntryInfo> {
        val out = ArrayList<ArchiveEntryInfo>()
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (out.size >= ARCHIVE_ENTRIES_MAX) {
                    throw IOException("archive exceeds $ARCHIVE_ENTRIES_MAX entries")
                }
                if (!isSafeRelativePath(entry.name)) continue
                out.add(
                    ArchiveEntryInfo(
                        path = entry.name,
                        directory = entry.isDirectory,
                        size = maxOf(0L, entry.size),
                        modifiedMs = maxOf(0L, entry.time),
                    )
                )
            }
        }
        return out
    }

    @Throws(IOException::class)
    private fun extractZip(
        input: InputStream,
        onEntry: (ArchiveEntryInfo, InputStream) -> Unit,
    ): Int {
        var count = 0
        var totalBytes = 0L
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                count++
                if (count > ARCHIVE_ENTRIES_MAX) {
                    throw IOException("archive exceeds $ARCHIVE_ENTRIES_MAX entries")
                }
                if (!isSafeRelativePath(entry.name)) {
                    throw IOException("unsafe archive path: ${entry.name}")
                }
                val info =
                    ArchiveEntryInfo(
                        path = entry.name,
                        directory = entry.isDirectory,
                        size = maxOf(0L, entry.size),
                        modifiedMs = maxOf(0L, entry.time),
                    )
                val bounded =
                    BoundedInputStream(zis, ARCHIVE_UNPACKED_BYTES_MAX - totalBytes) { added ->
                        totalBytes += added
                    }
                onEntry(info, bounded)
            }
        }
        return count
    }

    @Throws(IOException::class)
    private fun listTar(input: InputStream): List<ArchiveEntryInfo> {
        val out = ArrayList<ArchiveEntryInfo>()
        val header = ByteArray(TAR_BLOCK_BYTES)
        while (readFully(input, header)) {
            if (isZeroBlock(header)) break
            if (out.size >= ARCHIVE_ENTRIES_MAX) {
                throw IOException("archive exceeds $ARCHIVE_ENTRIES_MAX entries")
            }
            val info = parseTarHeader(header)
            if (isSafeRelativePath(info.path)) {
                out.add(info)
            }
            val skip = info.size + ((TAR_BLOCK_BYTES - (info.size % TAR_BLOCK_BYTES)) % TAR_BLOCK_BYTES)
            skipBytes(input, skip)
        }
        return out
    }

    @Throws(IOException::class)
    private fun extractTar(
        input: InputStream,
        onEntry: (ArchiveEntryInfo, InputStream) -> Unit,
    ): Int {
        val header = ByteArray(TAR_BLOCK_BYTES)
        var count = 0
        var totalBytes = 0L
        while (readFully(input, header)) {
            if (isZeroBlock(header)) break
            count++
            if (count > ARCHIVE_ENTRIES_MAX) {
                throw IOException("archive exceeds $ARCHIVE_ENTRIES_MAX entries")
            }
            val info = parseTarHeader(header)
            if (!isSafeRelativePath(info.path)) {
                throw IOException("unsafe archive path: ${info.path}")
            }
            totalBytes += info.size
            if (totalBytes > ARCHIVE_UNPACKED_BYTES_MAX) {
                throw IOException("archive exceeds max unpacked size")
            }
            val payload = ByteArrayOutputStream(minOf(info.size, BUFFER_BYTES.toLong()).toInt())
            var remaining = info.size
            val buf = ByteArray(BUFFER_BYTES)
            while (remaining > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) throw IOException("truncated tar entry: ${info.path}")
                payload.write(buf, 0, n)
                remaining -= n
            }
            val pad = ((TAR_BLOCK_BYTES - (info.size % TAR_BLOCK_BYTES)) % TAR_BLOCK_BYTES)
            skipBytes(input, pad)
            onEntry(info, payload.toByteArray().inputStream())
        }
        return count
    }

    private fun parseTarHeader(header: ByteArray): ArchiveEntryInfo {
        val name = readCString(header, 0, 100)
        val prefix = readCString(header, 345, 155)
        val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name
        val size = parseOctal(header, 124, 12)
        val mtimeSec = parseOctal(header, 136, 12)
        val typeFlag = header[156].toInt().toChar()
        val isDir = typeFlag == '5' || fullName.endsWith("/")
        return ArchiveEntryInfo(
            path = fullName,
            directory = isDir,
            size = if (isDir) 0L else size,
            modifiedMs = mtimeSec * 1000L,
        )
    }

    private fun readCString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = minOf(buf.size, offset + length)
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8)
    }

    private fun parseOctal(buf: ByteArray, offset: Int, length: Int): Long {
        val text = readCString(buf, offset, length).trim()
        if (text.isEmpty()) return 0L
        return text.toLongOrNull(8) ?: 0L
    }

    private fun writeOctal(buf: ByteArray, offset: Int, length: Int, value: Long) {
        val text = value.toString(8).padStart(length - 1, '0')
        text.toByteArray(Charsets.US_ASCII).copyInto(buf, offset, 0, minOf(text.length, length - 1))
        buf[offset + length - 1] = 0
    }

    private fun isZeroBlock(block: ByteArray): Boolean = block.all { it == 0.toByte() }

    private fun readFully(input: InputStream, dest: ByteArray): Boolean {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private fun skipBytes(input: InputStream, count: Long) {
        var remaining = count
        val discard = ByteArray(minOf(count, BUFFER_BYTES.toLong()).toInt())
        while (remaining > 0L) {
            val n = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
            if (n < 0) break
            remaining -= n
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val remainingLimitBytes: Long,
        private val onRead: (Long) -> Unit,
    ) : InputStream() {
        private var consumed = 0L

        override fun read(): Int {
            if (consumed >= remainingLimitBytes) throw IOException("archive exceeds max unpacked size")
            val b = delegate.read()
            if (b >= 0) {
                consumed++
                onRead(1L)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (consumed >= remainingLimitBytes) throw IOException("archive exceeds max unpacked size")
            val allowed = minOf(len.toLong(), remainingLimitBytes - consumed).toInt()
            val n = delegate.read(b, off, allowed)
            if (n > 0) {
                consumed += n.toLong()
                onRead(n.toLong())
            }
            return n
        }
    }
}

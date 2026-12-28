package moe.shizuku.manager.files

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Pure JDK + streaming ustar tar/tar.gz/zip archive helpers with zip-bomb and path-traversal bounds. */
object ArchiveCodec {
    const val ARCHIVE_ENTRIES_MAX = 32_768
    const val ARCHIVE_UNPACKED_BYTES_MAX = 2L * 1024 * 1024 * 1024
    private const val TAR_BLOCK_BYTES = 512
    const val HEAD_BYTES = TAR_BLOCK_BYTES
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val EMPTY_ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x05, 0x06)
    private val GZIP_MAGIC = byteArrayOf(0x1F, 0x8B.toByte())
    private const val BUFFER_BYTES = 64 * 1024
    private const val OCTAL = 8
    private const val BYTE_MASK = 0xFF
    private const val MS_PER_SECOND = 1000L
    private const val TAR_FOLDER_MODE = 0x1EDL
    private const val TAR_FILE_MODE = 0x1A4L

    /** Where a ustar header keeps what, in bytes. */
    private const val TAR_LONG_NAME = 'L'
    private const val TAR_LONG_LINK = 'K'
    private const val TAR_PAX = 'x'
    private const val TAR_PAX_FOR_ALL = 'g'
    private const val TAR_FOLDER = '5'
    private val TAR_NOT_UNPACKED = setOf('1', '2', '3', '4', '6', 'D', 'V')

    /** A file with holes and one that goes on in another archive: their bytes are not the file's. */
    private val TAR_REFUSED = setOf('S', 'M')
    private const val PAX_SPARSE = "GNU.sparse."

    /** Entries about the one after them. */
    private const val TAR_NOTES_MAX = 8
    private const val TAR_NOTE_BYTES_MAX = 1024L * 1024

    private enum class TarField(val offset: Int, val length: Int) {
        NAME(0, 100),
        MODE(100, 8),
        UID(108, 8),
        GID(116, 8),
        SIZE(124, 12),
        MODIFIED(136, 12),
        CHECKSUM(148, 8),
        TYPE(156, 1),
        MAGIC(257, 6),
        VERSION(263, 2),
        PREFIX(345, 155),
    }

    enum class Format(val wire: String) {
        ZIP("zip"),
        APKS("apks"),
        XAPK("xapk"),
        TAR("tar"),
        TAR_GZ("tar_gz");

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

            /** By the first bytes of a file, whatever it is called; needs [HEAD_BYTES] of them to know a tar. */
            fun fromContent(head: ByteArray): Format? =
                when {
                    head.startsWith(ZIP_MAGIC) || head.startsWith(EMPTY_ZIP_MAGIC) -> ZIP
                    head.startsWith(GZIP_MAGIC) -> TAR_GZ
                    head.size >= TAR_BLOCK_BYTES && isTarHeader(head) -> TAR
                    else -> null
                }

            fun fromWire(value: String): Format? = entries.firstOrNull { it.wire == value }
        }
    }

    data class ArchiveEntryInfo(
        val path: String,
        val kind: Kind,
        val size: Long,
        val modifiedMs: Long,
    ) {
        enum class Kind {
            FILE,
            FOLDER,

            /** A link, a device or a label, which is not unpacked. */
            OTHER,
        }

        val directory: Boolean
            get() = kind == Kind.FOLDER
    }

    private fun kindOf(directory: Boolean): ArchiveEntryInfo.Kind = if (directory) FOLDER else FILE

    fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || path.startsWith("\\")) return false
        return path.split('/', '\\').none { it == ".." }
    }

    @Throws(IOException::class)
    fun list(input: InputStream, format: Format): List<ArchiveEntryInfo> =
        when (format) {
            Format.ZIP,
            Format.APKS,
            Format.XAPK -> listZip(input)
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
            Format.ZIP,
            Format.APKS,
            Format.XAPK -> extractZip(input, onEntry)
            Format.TAR -> extractTar(input, onEntry)
            Format.TAR_GZ -> GZIPInputStream(input).use { gz -> extractTar(gz, onEntry) }
        }

    /** What goes into an archive as [path], a folder when that ends in `/`; its bytes are [file]'s. */
    data class Source(val path: String, val file: String, val size: Long, val modifiedMs: Long) {
        val directory: Boolean
            get() = path.endsWith("/")
    }

    /** [content] writes the bytes of one source and says whether to go on. */
    @Throws(IOException::class)
    fun write(output: OutputStream, format: Format, sources: List<Source>, content: (Source, OutputStream) -> Boolean) {
        sources.forEach { require(isSafeRelativePath(it.path)) { "unsafe archive path: ${it.path}" } }
        when (format) {
            Format.ZIP,
            Format.APKS,
            Format.XAPK -> writeZip(output, sources, content)
            Format.TAR -> writeTar(output, sources, content)
            Format.TAR_GZ -> GZIPOutputStream(output).use { writeTar(it, sources, content) }
        }
    }

    private fun writeZip(output: OutputStream, sources: List<Source>, content: (Source, OutputStream) -> Boolean) {
        ZipOutputStream(output).use { zip ->
            for (source in sources) {
                zip.putNextEntry(ZipEntry(source.path).apply { time = source.modifiedMs })
                val goesOn = content(source, zip)
                zip.closeEntry()
                if (!goesOn) return
            }
        }
    }

    private fun writeTar(output: OutputStream, sources: List<Source>, content: (Source, OutputStream) -> Boolean) {
        for (source in sources) {
            output.write(tarHeader(source))
            val exact = ExactOutputStream(output, source.size)
            if (!content(source, exact)) return
            if (exact.missing > 0L) throw IOException("${source.path} became shorter while it was read")
            val pad = (TAR_BLOCK_BYTES - (source.size % TAR_BLOCK_BYTES)) % TAR_BLOCK_BYTES
            output.write(ByteArray(pad.toInt()))
        }
        output.write(ByteArray(TAR_BLOCK_BYTES * 2))
    }

    private fun tarHeader(source: Source): ByteArray {
        val header = ByteArray(TAR_BLOCK_BYTES)
        val name = source.path.toByteArray(Charsets.UTF_8)
        if (name.size > TarField.NAME.length) {
            throw IOException("a tar cannot hold a name this long: ${source.path}")
        }
        name.copyInto(header)
        writeOctal(header, TarField.MODE, if (source.directory) TAR_FOLDER_MODE else TAR_FILE_MODE)
        writeOctal(header, TarField.UID, 0L)
        writeOctal(header, TarField.GID, 0L)
        writeOctal(header, TarField.SIZE, source.size)
        writeOctal(header, TarField.MODIFIED, source.modifiedMs / MS_PER_SECOND)
        header[TarField.TYPE.offset] = (if (source.directory) '5' else '0').code.toByte()
        writeAscii(header, TarField.MAGIC, "ustar\u0000")
        writeAscii(header, TarField.VERSION, "00")
        val digits = checksumOf(header).toString(OCTAL).padStart(TarField.CHECKSUM.length - 2, '0')
        writeAscii(header, TarField.CHECKSUM, "$digits\u0000 ")
        return header
    }

    /** The sum counts its own field as spaces. */
    private fun checksumOf(header: ByteArray): Int {
        val field = TarField.CHECKSUM.offset until TarField.CHECKSUM.offset + TarField.CHECKSUM.length
        return header.withIndex().sumOf { (at, byte) -> if (at in field) ' '.code else byte.toInt() and BYTE_MASK }
    }

    /** Old tars have no magic number, and every one has this sum. */
    private fun isTarHeader(header: ByteArray): Boolean =
        parseOctal(header, TarField.CHECKSUM) == checksumOf(header).toLong()

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    /** A tar names a file's size before its bytes, so no more than that may follow. */
    private class ExactOutputStream(private val output: OutputStream, var missing: Long) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > missing) throw IOException("a file grew while it was read")
            output.write(b, off, len)
            missing -= len
        }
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
                        kind = kindOf(entry.isDirectory),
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
                        kind = kindOf(entry.isDirectory),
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
        while (true) {
            val info = nextTarEntry(input, header) ?: break
            if (out.size >= ARCHIVE_ENTRIES_MAX) {
                throw IOException("archive exceeds $ARCHIVE_ENTRIES_MAX entries")
            }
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
        while (true) {
            val info = nextTarEntry(input, header) ?: break
            count++
            if (count > ARCHIVE_ENTRIES_MAX) {
                throw IOException("archive exceeds $ARCHIVE_ENTRIES_MAX entries")
            }
            if (!isSafeRelativePath(info.path)) {
                throw IOException("unsafe archive path: ${info.path}")
            }
            totalBytes += info.size
            if (totalBytes > ARCHIVE_UNPACKED_BYTES_MAX) {
                throw IOException("archive exceeds max unpacked size")
            }
            val payload = EntryInputStream(input, info.size)
            onEntry(info, payload)
            payload.skipRest()
            if (payload.remaining > 0L) throw IOException("truncated tar entry: ${info.path}")
            skipBytes(input, (TAR_BLOCK_BYTES - (info.size % TAR_BLOCK_BYTES)) % TAR_BLOCK_BYTES)
        }
        return count
    }

    @Throws(IOException::class)
    private fun parseTarHeader(header: ByteArray): ArchiveEntryInfo {
        if (!isTarHeader(header)) throw IOException("not a tar, or a damaged one")
        val name = readCString(header, TarField.NAME)
        val prefix = readCString(header, TarField.PREFIX)
        val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name
        val size = parseOctal(header, TarField.SIZE)
        val mtimeSec = parseOctal(header, TarField.MODIFIED)
        val typeFlag = header[TarField.TYPE.offset].toInt().toChar()
        if (typeFlag in TAR_REFUSED) throw IOException("$fullName is of a kind ($typeFlag) that cannot be unpacked")
        val kind: ArchiveEntryInfo.Kind =
            when {
                typeFlag in TAR_NOT_UNPACKED -> OTHER
                typeFlag == TAR_FOLDER || fullName.endsWith("/") -> FOLDER
                else -> FILE
            }
        return ArchiveEntryInfo(fullName, kind, if (kind == FOLDER) 0L else size, mtimeSec * MS_PER_SECOND)
    }

    /** The next entry under its full name, which other tools put into entries of their own before it. */
    @Throws(IOException::class)
    private fun nextTarEntry(input: InputStream, header: ByteArray): ArchiveEntryInfo? {
        var name: String? = null
        var size: Long? = null
        repeat(TAR_NOTES_MAX) {
            if (!readFully(input, header) || isZeroBlock(header)) return null
            val info = parseTarHeader(header)
            when (header[TarField.TYPE.offset].toInt().toChar()) {
                TAR_LONG_NAME -> name = readNote(input, info.size).decodeToString().trimEnd('\u0000')
                TAR_PAX -> {
                    val fields = paxFields(readNote(input, info.size))
                    if (fields.keys.any { it.startsWith(PAX_SPARSE) }) {
                        throw IOException("${fields["path"] ?: info.path} has holes, and cannot be unpacked")
                    }
                    name = fields["path"] ?: name
                    size = fields["size"]?.toLongOrNull() ?: size
                }
                TAR_LONG_LINK,
                TAR_PAX_FOR_ALL -> {
                    val _ = readNote(input, info.size)
                }
                else -> {
                    val path = name ?: info.path
                    val kind = if (info.kind == FILE && path.endsWith("/")) FOLDER else info.kind
                    val bytes = if (kind == FOLDER) 0L else size ?: info.size
                    if (bytes < 0L) throw IOException("damaged tar: $path of $bytes bytes")
                    return info.copy(path = path, kind = kind, size = bytes)
                }
            }
        }
        throw IOException("damaged tar: a file with no end of names")
    }

    private fun readNote(input: InputStream, size: Long): ByteArray {
        if (size !in 0..TAR_NOTE_BYTES_MAX) throw IOException("damaged tar: a name of $size bytes")
        val note = ByteArray(size.toInt())
        if (!readFully(input, note)) throw IOException("truncated tar")
        skipBytes(input, (TAR_BLOCK_BYTES - (size % TAR_BLOCK_BYTES)) % TAR_BLOCK_BYTES)
        return note
    }

    /** Records of `length key=value\n`, the length counting itself in bytes. A value may be no text. */
    @Throws(IOException::class)
    private fun paxFields(note: ByteArray): Map<String, String> = buildMap {
        var at = 0
        while (at < note.size) {
            val space = (at until note.size).firstOrNull { note[it] == ' '.code.toByte() } ?: throw damagedPax()
            val length = note.decodeToString(at, space).toIntOrNull() ?: throw damagedPax()
            val end = at + length
            if (length <= space - at || end > note.size) throw damagedPax()
            val record = note.decodeToString(space + 1, end).removeSuffix("\n")
            put(record.substringBefore('='), record.substringAfter('=', ""))
            at = end
        }
    }

    private fun damagedPax() = IOException("damaged tar: a note that cannot be read")

    private fun readCString(buf: ByteArray, field: TarField): String {
        var end = field.offset
        val limit = field.offset + field.length
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, field.offset, end - field.offset, Charsets.UTF_8)
    }

    /** GNU tar writes what octal digits cannot hold as a binary number, marked by the first bit. */
    private fun parseOctal(buf: ByteArray, field: TarField): Long =
        if (buf[field.offset] < 0) {
            (field.offset + 1 until field.offset + field.length).fold(0L) { value, at ->
                (value shl Byte.SIZE_BITS) or (buf[at].toLong() and BYTE_MASK.toLong())
            }
        } else {
            readCString(buf, field).trim().toLongOrNull(OCTAL) ?: 0L
        }

    private fun writeAscii(buf: ByteArray, field: TarField, text: String) {
        text.toByteArray(Charsets.US_ASCII).copyInto(buf, field.offset)
    }

    private fun writeOctal(buf: ByteArray, field: TarField, value: Long) {
        val digits = value.toString(OCTAL)
        if (digits.length >= field.length) throw IOException("a tar cannot hold a file this large")
        writeAscii(buf, field, digits.padStart(field.length - 1, '0'))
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

    /** The bytes of one tar entry, which ends without the stream around it ending. */
    private class EntryInputStream(private val input: InputStream, var remaining: Long) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and BYTE_MASK
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining == 0L) return -1
            val read = input.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (read > 0) remaining -= read
            return read
        }

        fun skipRest() {
            val discard = ByteArray(BUFFER_BYTES)
            do {
                val read = read(discard, 0, discard.size)
            } while (read > 0)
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

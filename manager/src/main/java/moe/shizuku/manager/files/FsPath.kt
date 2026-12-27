package moe.shizuku.manager.files

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Pure filesystem path helpers with lossless raw-byte preservation so non-UTF-8 filenames round-trip without silent
 * corruption across the Kotlin <-> Lua boundary.
 */
object FsPath {
    const val NAME_BYTES_MAX = 255

    private val ARCHIVE_SUFFIXES = listOf(".tar.gz", ".tgz", ".zip", ".apks", ".xapk", ".tar")

    data class RawPath(val raw: ByteArray, val display: String) {
        override fun equals(other: Any?): Boolean =
            this === other || (other is RawPath && raw.contentEquals(other.raw) && display == other.display)

        override fun hashCode(): Int = 31 * raw.contentHashCode() + display.hashCode()
    }

    fun fromBytes(raw: ByteArray): RawPath {
        val decoder =
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val display = decoder.decode(ByteBuffer.wrap(raw)).toString()
        return RawPath(raw = raw.copyOf(), display = display)
    }

    fun fromDisplay(path: String): RawPath = RawPath(raw = path.toByteArray(Charsets.UTF_8), display = path)

    fun parentOf(path: String): String? {
        if (path.isEmpty() || path == "/") return null
        val trimmed = path.trimEnd('/')
        if (trimmed.isEmpty()) return null
        val idx = trimmed.lastIndexOf('/')
        return when {
            idx < 0 -> null
            idx == 0 -> "/"
            else -> trimmed.substring(0, idx)
        }
    }

    fun join(dir: String, name: String): String {
        val cleanName = name.trimStart('/')
        if (dir.isEmpty()) return "/$cleanName"
        return if (dir.endsWith("/")) "$dir$cleanName" else "$dir/$cleanName"
    }

    fun normalize(path: String): String {
        if (path.isEmpty()) return "/"
        val isAbsolute = path.startsWith("/")
        val parts = ArrayDeque<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "",
                "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(segment)
            }
        }
        val joined = parts.joinToString("/")
        return when {
            isAbsolute -> "/$joined"
            joined.isEmpty() -> "."
            else -> joined
        }
    }

    fun extensionOf(name: String): String {
        val lower = name.lowercase()
        if (lower.endsWith(".tar.gz")) return "tar.gz"
        val dot = lower.lastIndexOf('.')
        return if (dot > 0 && dot < lower.length - 1) lower.substring(dot + 1) else ""
    }

    fun isArchiveName(name: String): Boolean {
        val lower = name.lowercase()
        return ARCHIVE_SUFFIXES.any { lower.endsWith(it) }
    }
}

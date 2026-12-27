package moe.shizuku.manager.ext.store

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

private const val COMMIT_SHOWN_CHARS = 7
private const val REPO_ENTRIES_MAX = 10_000
private const val PACKAGE_FILES_MAX = 256
private const val PACKAGE_FILE_BYTES_MAX = 1024 * 1024

internal val ExtensionTrack.Head.shown: String
    get() = commit.take(COMMIT_SHOWN_CHARS)

/** The last commits of a repository's default branch, the newest first. */
internal data class HeadCommits(val newest: Commit, val older: List<Commit>) {
    data class Commit(val sha: String, val title: String)

    /** What was done after [sha], or as far back as is known. */
    fun notesSince(sha: String): String =
        (listOf(newest) + older).takeWhile { it.sha != sha }.joinToString("\n") { "- ${it.title}" }

    companion object {
        fun parse(body: String): HeadCommits? {
            val array = JSONArray(body)
            val commits =
                List(array.length()) {
                    val item = array.getJSONObject(it)
                    Commit(
                        item.getString("sha"),
                        item.getJSONObject("commit").getString("message").lineSequence().first(),
                    )
                }
            return commits.firstOrNull()?.let { HeadCommits(it, commits.drop(1)) }
        }
    }
}

/** The files of a repository at one commit, each with the hash of its content. */
internal data class HeadTree(val hashes: Map<String, String>) {
    /** Where the repository keeps [id], or null when it has no such extension. */
    fun placeOf(id: String): ExtensionPlace? =
        listOf(ExtensionPlace.Module(id), ExtensionPlace.Root).firstOrNull { it.manifest in hashes }

    /** Alike for two commits whose files in [place] are. */
    fun revisionOf(place: ExtensionPlace): String {
        val digest = MessageDigest.getInstance("SHA-256")
        hashes
            .mapNotNull { (path, hash) -> place.packaged(path)?.let { "$it $hash\n" } }
            .sorted()
            .forEach { digest.update(it.toByteArray()) }
        return digest.digest().toHexString()
    }

    companion object {
        /** Null when GitHub left files out, as it does for very large repositories. */
        fun parse(body: String): HeadTree? {
            val root = JSONObject(body)
            if (root.optBoolean("truncated")) return null
            val tree = root.getJSONArray("tree")
            val files = List(tree.length()) { tree.getJSONObject(it) }.filter { it.optString("type") == "blob" }
            return HeadTree(files.associate { it.getString("path") to it.getString("sha") })
        }
    }
}

/** Where in a repository an extension is. */
sealed interface ExtensionPlace {
    val manifest: String

    /** What the package calls the file at [path] of the repository; null for one that is not part of it. */
    fun packaged(path: String): String?

    data object Root : ExtensionPlace {
        override val manifest = "manifest.lua"

        override fun packaged(path: String): String? = path.takeIf(::isShipped)
    }

    data class Module(val id: String) : ExtensionPlace {
        private val folder = "extensions/$id/"
        override val manifest = "${folder}manifest.lua"

        /** The modules of a repository share its `lib`. */
        override fun packaged(path: String): String? =
            when {
                !isShipped(path) -> null
                path.startsWith(folder) -> path.removePrefix(folder)
                path.startsWith("lib/") -> path
                else -> null
            }
    }
}

internal fun isShipped(path: String): Boolean =
    path.endsWith(".lua") && !path.endsWith("_test.lua") && path.substringAfterLast('/') != "test.lua"

/** The package of the extension in [place], from GitHub's archive of its repository. */
@Throws(IOException::class)
internal fun packageFrom(archive: InputStream, place: ExtensionPlace): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip -> ZipInputStream(archive).use { copyPackage(it, zip, place) } }
    return out.toByteArray()
}

private fun copyPackage(source: ZipInputStream, zip: ZipOutputStream, place: ExtensionPlace) {
    var entries = 0
    var files = 0
    while (true) {
        val entry = source.nextEntry ?: break
        if (++entries > REPO_ENTRIES_MAX) throw IOException("the repository has over $REPO_ENTRIES_MAX files")
        // GitHub puts all of it into one folder, named after the repository and the commit.
        val name = place.packaged(entry.name.substringAfter('/', "")) ?: continue
        if (++files > PACKAGE_FILES_MAX) throw IOException("the extension has over $PACKAGE_FILES_MAX files")
        val bytes =
            ExtensionStore.readBounded(source, PACKAGE_FILE_BYTES_MAX)
                ?: throw IOException("$name is over $PACKAGE_FILE_BYTES_MAX bytes")
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }
}

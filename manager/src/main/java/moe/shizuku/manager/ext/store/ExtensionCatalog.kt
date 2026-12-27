package moe.shizuku.manager.ext.store

import java.io.IOException
import java.net.HttpURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.cap.userLanguageTags
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.manifest.ManifestText
import moe.shizuku.manager.utils.SimpleHttp
import org.json.JSONObject

data class ExtensionRepo(
    val fullName: String,
    val htmlUrl: String = "",
    val description: String = "",
    val stars: Int = 0,
    val ownerLogin: String = "",
    val defaultBranch: String = "main",
) {
    val name: String
        get() = fullName.substringAfter('/')
}

/** A single discoverable Lua extension module (multiple may come from one repository's `index.json`). */
data class CatalogEntry(
    val repoFullName: String,
    val moduleId: String,
    val name: String,
    val description: String = "",
    val version: String = "",
    val stars: Int = 0,
    val ownerLogin: String = "",
    val htmlUrl: String = "",
    val defaultBranch: String = "main",
    /** Null for a repository that is one extension, without an index. */
    val assetName: String? = null,
    val defaultInstalled: Boolean = true,
)

data class ExtensionReleaseAsset(
    val name: String,
    val url: String,
)

data class ExtensionRelease(
    val tag: String = "",
    val body: String = "",
    val assets: List<ExtensionReleaseAsset> = emptyList(),
) {
    val version: String
        get() = tag.removePrefix("v").removePrefix("V")

    /** The package that an index calls [name], or without an index the first package there is. */
    fun assetFor(name: String?): ExtensionReleaseAsset? =
        if (name != null) {
            assets.firstOrNull { it.name.equals(name, ignoreCase = true) }
        } else {
            assets.firstOrNull { asset -> PACKAGE_SUFFIXES.any { asset.name.endsWith(it, ignoreCase = true) } }
        }

    private companion object {
        val PACKAGE_SUFFIXES = listOf(".kiri", ".zip", ".lua")
    }
}

data class ExtensionUpdate(
    val extension: InstalledExtension,
    val repoFullName: String,
    val currentVersion: String,
    val latestVersion: String,
    val changelog: String,
    val source: ExtensionPackage,
)

enum class ExtensionChannel {
    RELEASES,
    HEAD,
}

/** One package to download. */
sealed interface ExtensionPackage {
    val repoFullName: String

    data class Released(override val repoFullName: String, val asset: ExtensionReleaseAsset) : ExtensionPackage

    data class Head(override val repoFullName: String, val place: ExtensionPlace, val track: ExtensionTrack.Head) :
        ExtensionPackage
}

class DownloadedPackage(val fileName: String, val bytes: ByteArray, val track: ExtensionTrack)

/** What a repository says about the extensions in it. */
internal sealed interface RepoIndex {
    data class Listed(val entries: List<CatalogEntry>) : RepoIndex

    /** The repository has no index: it is one extension, as old as its release's tag. */
    data object Missing : RepoIndex

    data object Unread : RepoIndex
}

/** The updates found, and how many of the [asked] repositories did not answer. */
data class ExtensionUpdateCheck(val updates: List<ExtensionUpdate>, val asked: Int, val unanswered: Int) {
    val failed: Boolean
        get() = asked > 0 && unanswered == asked
}

/**
 * Discovers Lua extensions from GitHub repositories tagged `kirizuku-extensions` / `kiri-extensions` (supporting both
 * multi-module `index.json` repos and single-module `manifest.lua` repos), and checks for independent module updates
 * with GitHub release changelogs.
 */
object ExtensionCatalog {
    const val PRIMARY_TOPIC = "kirizuku-extensions"
    const val OFFICIAL_REPO = ExtensionStore.OFFICIAL_REPO
    val TOPICS = listOf(PRIMARY_TOPIC, "kiri-extensions")

    private const val GH_PROXY = "https://gh-proxy.com/"
    private val API_MIRRORS = listOf(GH_PROXY)
    private val FILE_MIRRORS = listOf(GH_PROXY, "https://ghfast.top/", "https://ghproxy.net/")
    private const val CHECKS_AT_ONCE = 6
    private const val JSON_BYTES_MAX = 1024 * 1024
    private const val MANIFEST_BYTES_MAX = 16 * 1024
    private const val REPO_ARCHIVE_BYTES_MAX = 32 * 1024 * 1024
    private const val COMMITS_SHOWN_MAX = 20

    suspend fun discover(topics: List<String> = TOPICS): List<CatalogEntry> =
        withContext(Dispatchers.IO) {
            val answers = topics.map { topic -> runCatching { searchTopic(topic) } }
            val seedRepos =
                (listOf(OFFICIAL_REPO) + ExtensionStore.OWN_REPOS.values).map { fullName ->
                    ExtensionRepo(
                        fullName = fullName,
                        htmlUrl = "https://github.com/$fullName",
                        description = "Official sandboxed Lua extensions for Kirizuku",
                        ownerLogin = fullName.substringBefore('/'),
                        defaultBranch = "main",
                    )
                }
            val searched = answers.mapNotNull { it.getOrNull() }
            val candidates = mergeRepos(listOf(seedRepos) + searched)
            val entries =
                candidates
                    .chunked(CHECKS_AT_ONCE)
                    .flatMap { chunk ->
                        coroutineScope {
                            chunk.map { repo -> async { expandRepo(repo) } }.awaitAll()
                        }
                    }
                    .flatten()
            if (entries.isEmpty() && answers.all { it.isFailure }) {
                throw answers.first().exceptionOrNull() ?: IOException("GitHub search failed")
            }
            entries
        }

    suspend fun checkUpdates(installed: List<InstalledExtension>): ExtensionUpdateCheck =
        withContext(Dispatchers.IO) {
            val byRepo =
                installed
                    .filter { !it.hidden && !it.sourceRepo.isNullOrBlank() }
                    .groupBy { requireNotNull(it.sourceRepo) }
            val answers =
                byRepo.entries.chunked(CHECKS_AT_ONCE).flatMap { chunk ->
                    coroutineScope {
                        chunk.map { (repo, modules) -> async { checkRepoUpdates(repo, modules) } }.awaitAll()
                    }
                }
            ExtensionUpdateCheck(
                updates = answers.filterNotNull().flatten(),
                asked = answers.size,
                unanswered = answers.count { it == null },
            )
        }

    /** What [channel] has of the extension [id], or null when it has none or did not answer. */
    suspend fun find(repoFullName: String, id: String, channel: ExtensionChannel): ExtensionPackage? =
        withContext(Dispatchers.IO) {
            when (channel) {
                ExtensionChannel.RELEASES -> {
                    val name =
                        when (val index = fetchIndex(ExtensionRepo(fullName = repoFullName))) {
                            is RepoIndex.Listed ->
                                index.entries.firstOrNull { it.moduleId == id }?.assetName ?: return@withContext null
                            RepoIndex.Missing -> null
                            RepoIndex.Unread -> return@withContext null
                        }
                    fetchRelease(repoFullName)?.assetFor(name)?.let { ExtensionPackage.Released(repoFullName, it) }
                }
                ExtensionChannel.HEAD -> {
                    val commit = fetchCommits(repoFullName)?.newest ?: return@withContext null
                    fetchTree(repoFullName, commit.sha)?.let { headPackage(repoFullName, commit, it, id) }
                }
            }
        }

    suspend fun download(source: ExtensionPackage): DownloadedPackage? =
        withContext(Dispatchers.IO) {
            when (source) {
                is ExtensionPackage.Released ->
                    downloadFile(source.asset.url, ExtensionStore.ARCHIVE_BYTES_MAX)?.let {
                        DownloadedPackage(source.asset.name, it, ExtensionTrack.Releases)
                    }
                is ExtensionPackage.Head -> {
                    val url = "https://github.com/${source.repoFullName}/archive/${source.track.commit}.zip"
                    val archive = downloadFile(url, REPO_ARCHIVE_BYTES_MAX) ?: return@withContext null
                    runCatching { packageFrom(archive.inputStream(), source.place) }
                        .getOrNull()
                        ?.let { DownloadedPackage("${source.track.shown}.kiri", it, source.track) }
                }
            }
        }

    private fun downloadFile(address: String, bytesMax: Int): ByteArray? =
        (listOf(address) + FILE_MIRRORS.map { it + address }).firstNotNullOfOrNull { url ->
            runCatching {
                    SimpleHttp.get(url).use { resp ->
                        if (resp.isSuccessful) ExtensionStore.readBounded(resp.byteStream(), bytesMax) else null
                    }
                }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
        }

    private fun fetchRelease(repoFullName: String): ExtensionRelease? =
        runCatching { parseRelease(getJson("https://api.github.com/repos/$repoFullName/releases/latest")) }.getOrNull()

    private fun fetchCommits(repoFullName: String): HeadCommits? =
        runCatching {
                HeadCommits.parse(
                    getJson("https://api.github.com/repos/$repoFullName/commits?per_page=$COMMITS_SHOWN_MAX")
                )
            }
            .getOrNull()

    private fun fetchTree(repoFullName: String, commit: String): HeadTree? =
        runCatching {
                HeadTree.parse(getJson("https://api.github.com/repos/$repoFullName/git/trees/$commit?recursive=1"))
            }
            .getOrNull()

    private fun headPackage(
        repoFullName: String,
        commit: HeadCommits.Commit,
        tree: HeadTree,
        id: String,
    ): ExtensionPackage.Head? =
        tree.placeOf(id)?.let { place ->
            ExtensionPackage.Head(repoFullName, place, ExtensionTrack.Head(commit.sha, tree.revisionOf(place)))
        }

    internal fun mergeRepos(lists: List<List<ExtensionRepo>>): List<ExtensionRepo> {
        val merged = LinkedHashMap<String, ExtensionRepo>()
        lists.flatten().forEach { repo ->
            val key = repo.fullName.lowercase()
            val prev = merged[key]
            // Preserve the searched entry's stars/description if the seed entry arrived first.
            if (prev == null || (prev.stars == 0 && repo.stars > 0)) {
                merged[key] = repo
            }
        }
        return merged.values.toList()
    }

    internal fun parseSearchResponse(body: String): List<ExtensionRepo> {
        val root = JSONObject(body)
        val items = root.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val fullName = obj.optString("full_name", "")
                if (fullName.isBlank()) continue
                val owner = obj.optJSONObject("owner")
                add(
                    ExtensionRepo(
                        fullName = fullName,
                        htmlUrl = obj.optString("html_url", ""),
                        description = obj.optString("description", "").takeIf { it != "null" }.orEmpty(),
                        stars = obj.optInt("stargazers_count", 0),
                        ownerLogin = owner?.optString("login", "").orEmpty(),
                        defaultBranch = obj.optString("default_branch", "main").ifBlank { "main" },
                    )
                )
            }
        }
    }

    /** The modules that this app can run, named in the closest of [languages]. */
    internal fun parseIndexJson(
        body: String,
        repo: ExtensionRepo,
        languages: List<String> = emptyList(),
    ): List<CatalogEntry> {
        val root = JSONObject(body)
        val arr = root.optJSONArray("modules") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val name = obj.optString("name", id).trim()
                if (id.isEmpty() || name.isEmpty()) continue
                if (obj.optInt("api") != ExtensionManifest.CURRENT_API_VERSION) continue
                val description = obj.optString("description", "").takeIf { it != "null" }.orEmpty()
                val translations = ManifestText.allFromJson(obj.optJSONObject("translations"))
                val text = ManifestText.choose(languages, ManifestText(name, description), translations)
                add(
                    CatalogEntry(
                        repoFullName = repo.fullName,
                        moduleId = id,
                        name = text.name,
                        description = text.description,
                        version = obj.optString("version", "").trim(),
                        stars = repo.stars,
                        ownerLogin = repo.ownerLogin.ifBlank { repo.fullName.substringBefore('/') },
                        htmlUrl = repo.htmlUrl.ifBlank { "https://github.com/${repo.fullName}" },
                        defaultBranch = repo.defaultBranch,
                        assetName = obj.optString("asset", "").ifBlank { "$id.kiri" },
                        defaultInstalled = obj.optBoolean("default_installed", true),
                    )
                )
            }
        }
    }

    internal fun parseRelease(body: String): ExtensionRelease {
        val root = JSONObject(body)
        val tag = root.optString("tag_name", "")
        val notes = root.optString("body", "").takeIf { it != "null" }.orEmpty()
        val arr = root.optJSONArray("assets")
        val assets = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "")
                    val url = obj.optString("browser_download_url", "")
                    if (name.isNotBlank() && url.isNotBlank()) {
                        add(ExtensionReleaseAsset(name = name, url = url))
                    }
                }
            }
        }
        return ExtensionRelease(tag = tag, body = notes, assets = assets)
    }

    internal fun isNewerVersion(latest: String, current: String): Boolean {
        val latestParts = parseVersionParts(latest)
        val currentParts = parseVersionParts(current)
        if (latestParts.isEmpty()) return false
        val len = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until len) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    private fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split('.').mapNotNull { it.toIntOrNull() }
    }

    /** Null when nothing was found and something could not be read. */
    private fun checkRepoUpdates(repoFullName: String, modules: List<InstalledExtension>): List<ExtensionUpdate>? {
        val (onHead, released) = modules.partition { it.track is ExtensionTrack.Head }
        val answers =
            listOfNotNull(
                released.takeIf { it.isNotEmpty() }?.let { runCatching { checkReleases(repoFullName, it) } },
                onHead.takeIf { it.isNotEmpty() }?.let { runCatching { checkHead(repoFullName, it) } },
            )
        val found = answers.mapNotNull { it.getOrNull() }
        return found.flatten().takeIf { it.isNotEmpty() || found.size == answers.size }
    }

    private fun checkHead(repoFullName: String, modules: List<InstalledExtension>): List<ExtensionUpdate>? {
        val commits = fetchCommits(repoFullName) ?: return null
        val moved = modules.filter { (it.track as? ExtensionTrack.Head)?.commit != commits.newest.sha }
        if (moved.isEmpty()) return emptyList()
        return fetchTree(repoFullName, commits.newest.sha)?.let { headUpdates(repoFullName, commits, it, moved) }
    }

    /** The [modules] whose own files are others in [tree] than where they were taken from. */
    internal fun headUpdates(
        repoFullName: String,
        commits: HeadCommits,
        tree: HeadTree,
        modules: List<InstalledExtension>,
    ): List<ExtensionUpdate> = modules.mapNotNull { ext ->
        val installed = ext.track as? ExtensionTrack.Head ?: return@mapNotNull null
        val newest = headPackage(repoFullName, commits.newest, tree, ext.manifest.id.value) ?: return@mapNotNull null
        if (newest.track.revision == installed.revision) return@mapNotNull null
        ExtensionUpdate(
            extension = ext,
            repoFullName = repoFullName,
            currentVersion = installed.shown,
            latestVersion = newest.track.shown,
            changelog = commits.notesSince(installed.commit),
            source = newest,
        )
    }

    private fun checkReleases(repoFullName: String, modules: List<InstalledExtension>): List<ExtensionUpdate>? {
        val release = fetchRelease(repoFullName) ?: return null
        val index = fetchIndex(ExtensionRepo(fullName = repoFullName))
        return if (index == RepoIndex.Unread) null else updatesIn(release, index, repoFullName, modules)
    }

    /** The [modules] that [release] has newer. */
    internal fun updatesIn(
        release: ExtensionRelease,
        index: RepoIndex,
        repoFullName: String,
        modules: List<InstalledExtension>,
    ): List<ExtensionUpdate> {
        val packages =
            when (index) {
                is RepoIndex.Listed ->
                    index.entries.associate {
                        it.moduleId to (it.version.ifBlank { release.version } to release.assetFor(it.assetName))
                    }
                RepoIndex.Missing ->
                    listOfNotNull(modules.singleOrNull()).associate {
                        it.manifest.id.value to (release.version to release.assetFor(null))
                    }
                RepoIndex.Unread -> emptyMap()
            }
        return modules.mapNotNull { ext ->
            val (latestVersion, asset) = packages[ext.manifest.id.value] ?: return@mapNotNull null
            if (asset == null || !isNewerVersion(latestVersion, ext.manifest.version)) return@mapNotNull null
            ExtensionUpdate(
                extension = ext,
                repoFullName = repoFullName,
                currentVersion = ext.manifest.version,
                latestVersion = latestVersion,
                changelog = release.body,
                source = ExtensionPackage.Released(repoFullName, asset),
            )
        }
    }

    private fun expandRepo(repo: ExtensionRepo): List<CatalogEntry> =
        when (val index = fetchIndex(repo)) {
            is RepoIndex.Listed -> index.entries
            RepoIndex.Missing -> listOfNotNull(fetchManifest(repo)?.let { onlyEntry(repo, it, userLanguages()) })
            RepoIndex.Unread -> emptyList()
        }

    /** The one extension of a repository, or null when this app cannot run what [manifest] describes. */
    internal fun onlyEntry(repo: ExtensionRepo, manifest: String, languages: List<String>): CatalogEntry? {
        val extension = (ManifestLoader.load(manifest) as? ManifestResult.Ok)?.manifest?.inFirstOf(languages)
        return if (extension == null) null else onlyEntry(repo, extension)
    }

    private fun onlyEntry(repo: ExtensionRepo, manifest: ExtensionManifest) =
        CatalogEntry(
            repoFullName = repo.fullName,
            moduleId = manifest.id.value,
            name = manifest.name,
            description = manifest.description,
            version = manifest.version,
            stars = repo.stars,
            ownerLogin = repo.ownerLogin,
            htmlUrl = repo.htmlUrl.ifBlank { "https://github.com/${repo.fullName}" },
            defaultBranch = repo.defaultBranch,
        )

    private fun fetchIndex(repo: ExtensionRepo): RepoIndex =
        runCatching {
                val url = "https://raw.githubusercontent.com/${repo.fullName}/${repo.defaultBranch}/index.json"
                SimpleHttp.get(url, connectTimeoutMs = 8_000, readTimeoutMs = 10_000).use { resp ->
                    val body =
                        if (resp.isSuccessful) ExtensionStore.readBounded(resp.byteStream(), JSON_BYTES_MAX) else null
                    indexIn(
                        resp.code,
                        body?.toString(Charsets.UTF_8),
                        repo,
                        userLanguages(),
                    )
                }
            }
            .getOrDefault(RepoIndex.Unread)

    internal fun indexIn(status: Int, body: String?, repo: ExtensionRepo, languages: List<String>): RepoIndex =
        when {
            status == HttpURLConnection.HTTP_NOT_FOUND -> RepoIndex.Missing
            body == null -> RepoIndex.Unread
            else -> RepoIndex.Listed(parseIndexJson(body, repo, languages))
        }

    private fun userLanguages(): List<String> = userLanguageTags(ShizukuApplication.appContext)

    private fun fetchManifest(repo: ExtensionRepo): String? =
        fetchRaw(
            "https://raw.githubusercontent.com/${repo.fullName}/${repo.defaultBranch}/manifest.lua",
            MANIFEST_BYTES_MAX,
        )

    private fun fetchRaw(url: String, maxBytes: Int): String? =
        runCatching {
                SimpleHttp.get(url, connectTimeoutMs = 8_000, readTimeoutMs = 10_000).use { resp ->
                    if (!resp.isSuccessful) return@use null
                    ExtensionStore.readBounded(resp.byteStream(), maxBytes)?.toString(Charsets.UTF_8)
                }
            }
            .getOrNull()

    private fun searchTopic(topic: String): List<ExtensionRepo> =
        parseSearchResponse(getJson("https://api.github.com/search/repositories?q=topic:$topic&sort=stars&per_page=50"))

    private fun getJson(url: String): String {
        var failure = IOException("failed to fetch $url")
        for (candidate in listOf(url) + API_MIRRORS.map { it + url }) {
            try {
                return getOnce(candidate)
            } catch (e: IOException) {
                failure = e
            }
        }
        throw failure
    }

    private fun getOnce(url: String): String =
        SimpleHttp.get(url, headers = mapOf("Accept" to "application/vnd.github+json")).use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} for $url")
            ExtensionStore.readBounded(resp.byteStream(), JSON_BYTES_MAX)?.toString(Charsets.UTF_8)
                ?: throw IOException("response exceeds $JSON_BYTES_MAX bytes")
        }
}

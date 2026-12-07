package moe.shizuku.manager.module

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.shizuku.manager.utils.SimpleHttp

@Serializable
data class ModuleRepo(
    @SerialName("full_name") val fullName: String,
    @SerialName("html_url") val htmlUrl: String = "",
    val description: String = "",
    @SerialName("stargazers_count") val stars: Int = 0,
    val language: String? = null,
    @SerialName("updated_at") val updatedAt: String = "",
    val owner: Owner? = null,
    @SerialName("default_branch") val defaultBranch: String = "",
    // The directory's own fields beyond GitHub's, for its filters and sort orders.
    val category: String = "",
    @SerialName("added_at") val addedAt: String = "",
    val topics: List<String> = emptyList(),
    val release: RepoRelease? = null,
) {
    @Serializable
    data class Owner(
        val login: String = "",
        @SerialName("avatar_url") val avatarUrl: String = "",
    )

    @Serializable
    data class RepoRelease(
        val tag: String = "",
        val name: String = "",
        @SerialName("published_at") val publishedAt: String = "",
        @SerialName("apk_url") val apkUrl: String = "",
    )

    val name: String
        get() = fullName.substringAfter('/')

    val avatarUrl: String?
        get() = owner?.avatarUrl?.takeIf { it.isNotEmpty() }

    val releasedAt: String
        get() = release?.publishedAt.orEmpty()
}

@Serializable private data class RepoSearch(val items: List<ModuleRepo> = emptyList())

@Serializable
data class ReleaseAsset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
)

@Serializable
data class Release(
    @SerialName("tag_name") val tag: String = "",
    val assets: List<ReleaseAsset> = emptyList(),
) {
    val moduleZip: ReleaseAsset?
        get() = assets.firstOrNull { it.name.endsWith(".zip", ignoreCase = true) }
}

/**
 * No GitHub token: the index is a plain file, and the API's 60 calls an hour unauthenticated is enough for browsing.
 */
object ModuleCatalog {

    const val INDEX_URL = "https://raw.githubusercontent.com/rushiranpise/shizuku-modules/main/data/repos.json"

    /** Tried after a direct request fails; only gh-proxy serves the API. Only public URLs, never a credential. */
    private const val GH_PROXY = "https://gh-proxy.com/"
    private val API_MIRRORS = listOf(GH_PROXY)
    private val FILE_MIRRORS =
        listOf(
            GH_PROXY,
            "https://ghfast.top/",
            "https://ghproxy.net/",
        )

    /** The format's own topic. A claim, not proof, so [modules] checks every answer. */
    const val MODULE_TOPIC = "shevery-modules"

    /** Authors tag with whichever implementation they wrote against; a module for one is a module for all. */
    val MODULE_TOPICS = listOf(MODULE_TOPIC, "shizuku-modules", "shizuku-next-modules")

    /**
     * Most starred first. Each answer must have a root `module.prop` the installer's parser accepts: topics are wrong
     * often (the apps directory carries `shizuku-modules`). The checks use the raw host, which has no rate limit.
     */
    suspend fun modules(topics: List<String> = MODULE_TOPICS): List<ModuleRepo> =
        withContext(Dispatchers.IO) {
            val answers = topics.map { topic -> runCatching { searchTopic(topic) } }

            // All failing is the search being unavailable, not an empty list.
            if (answers.all { it.isFailure }) throw answers.first().exceptionOrNull() ?: return@withContext emptyList()

            val candidates = mergeModules(answers.mapNotNull { it.getOrNull() })

            candidates
                .chunked(MODULE_CHECKS_AT_ONCE)
                .flatMap { chunk ->
                    coroutineScope {
                        chunk.map { repo -> async { repo.takeIf { isModule(it) } } }.awaitAll()
                    }
                }
                .filterNotNull()
        }

    /** First answer per repository wins; names are compared case-insensitively, as search answers may differ. */
    internal fun mergeModules(lists: List<List<ModuleRepo>>): List<ModuleRepo> =
        lists.flatten().distinctBy { it.fullName.lowercase() }

    private suspend fun searchTopic(topic: String): List<ModuleRepo> =
        json
            .decodeFromString<RepoSearch>(
                get("https://api.github.com/search/repositories?q=topic:$topic&sort=stars&per_page=50")
            )
            .items

    private suspend fun isModule(repo: ModuleRepo): Boolean {
        val key = repo.fullName.lowercase()
        verified[key]?.let {
            return it
        }

        val holds = holdsModule(repo)
        verified[key] = holds

        return holds
    }

    /** The repository's branch, then the two conventions: a search answer does not always carry one. */
    private fun holdsModule(repo: ModuleRepo): Boolean =
        listOf(repo.defaultBranch, "main", "master")
            .filter { it.isNotBlank() }
            .distinct()
            .firstNotNullOfOrNull { branch ->
                runCatching { get("https://raw.githubusercontent.com/${repo.fullName}/$branch/module.prop") }
                    .getOrNull()
            }
            ?.let { ModuleProp.parse(it) != null } ?: false

    suspend fun latestRelease(repoFullName: String): Release? =
        withContext(Dispatchers.IO) {
            runCatching {
                    json.decodeFromString<Release>(get("https://api.github.com/repos/$repoFullName/releases/latest"))
                }
                .getOrNull()
        }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun index(url: String = INDEX_URL): List<ModuleRepo> =
        withContext(Dispatchers.IO) { json.decodeFromString(get(url)) }

    /** Null for an error or anything that is not an update. */
    suspend fun updateManifest(url: String): ModuleUpdate? =
        withContext(Dispatchers.IO) {
            runCatching { json.decodeFromString<ModuleUpdate>(get(url)) }.getOrNull()
        }

    /** For tens of megabytes headed for the shell's directory, without a copy in between. */
    suspend fun <T> stream(url: String, consume: suspend (InputStream) -> T): T =
        withContext(Dispatchers.IO) {
            firstReachable(url, "The download could not be reached.") { open(it) }
                .use { answer -> answer.byteStream().use { stream -> consume(stream) } }
        }

    /** Held whole: a module is a few hundred kilobytes at most. */
    suspend fun download(url: String): ByteArray =
        withContext(Dispatchers.IO) {
            firstReachable(url, "The download could not be reached.") { candidate ->
                open(candidate).use { response -> response.bytes() }
            }
        }

    private fun get(url: String): String =
        firstReachable(url, "The request could not be reached.") { candidate ->
            open(candidate).use { response -> response.string() }
        }

    /** A refusal every mirror would share stops; anything else moves on to the next candidate. */
    private inline fun <T> firstReachable(url: String, unreachable: String, attempt: (String) -> T): T {
        var failure: Exception? = null
        for (candidate in candidateUrls(url)) {
            try {
                return attempt(candidate)
            } catch (e: IOException) {
                failure = e
            } catch (e: HttpStatusException) {
                failure = e
                if (e.code in SAME_ON_EVERY_MIRROR) break
            }
        }
        throw failure ?: ModuleCatalogException(unreachable)
    }

    private fun open(url: String): SimpleHttp.Response {
        val response =
            SimpleHttp.get(
                url = url,
                headers = mapOf("User-Agent" to USER_AGENT),
                connectTimeoutMs = 20_000,
                readTimeoutMs = 30_000,
            )

        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw HttpStatusException(code, httpMessage(code))
        }

        return response
    }

    /** ghfast and ghproxy.net refuse API requests, so an API call never goes to them. */
    internal fun candidateUrls(url: String): List<String> {
        if (!isGitHub(url)) return listOf(url)

        val mirrors = if (isGitHubApi(url)) API_MIRRORS else FILE_MIRRORS
        return listOf(url) + mirrors.map { mirror -> mirror + url }
    }

    private fun isGitHub(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "api.github.com" ||
            host == "github.com" ||
            host == "codeload.github.com" ||
            host.endsWith(".githubusercontent.com")
    }

    private fun isGitHubApi(url: String): Boolean =
        runCatching { URI(url).host?.lowercase() }.getOrNull() == "api.github.com"

    private const val HTTP_UNPROCESSABLE_CONTENT = 422
    private const val HTTP_TOO_MANY_REQUESTS = 429

    /** Not 403: for public resources it is a rate limit, which a mirror may not share. */
    private val SAME_ON_EVERY_MIRROR =
        setOf(
            HttpURLConnection.HTTP_BAD_REQUEST,
            HttpURLConnection.HTTP_UNAUTHORIZED,
            HttpURLConnection.HTTP_NOT_FOUND,
            HTTP_UNPROCESSABLE_CONTENT,
        )

    private class HttpStatusException(val code: Int, message: String) : ModuleCatalogException(message)

    private const val MODULE_CHECKS_AT_ONCE = 6

    private val verified = ConcurrentHashMap<String, Boolean>()

    private const val USER_AGENT = "kirizuku"

    /** Without a token, a 403 can only mean the rate limit. */
    private fun httpMessage(code: Int): String =
        when (code) {
            HttpURLConnection.HTTP_FORBIDDEN,
            HTTP_TOO_MANY_REQUESTS -> "GitHub or its mirror is rate limiting this device. Try again in a little while."
            HttpURLConnection.HTTP_NOT_FOUND -> "That repository is not there any more."
            else -> "GitHub answered $code."
        }
}

open class ModuleCatalogException(message: String) : Exception(message)

package moe.shizuku.manager.utils

import android.widget.Toast
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.UpdateEvent

object UpdateHelper {
    private val app = ShizukuApplication.application
    private val appContext = ShizukuApplication.appContext

    private val json = Json { ignoreUnknownKeys = true }

    data class Version(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val commit: Int,
    ) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(
                this,
                other,
                { it.major },
                { it.minor },
                { it.patch },
                { it.commit },
            )

        override fun toString(): String = if (commit == 0) "$major.$minor.$patch" else "$major.$minor.$patch.r$commit"

        companion object {
            private val PATTERN = Regex("""(\d+)\.(\d+)\.(\d+)(?:\.r(\d+))?""")

            fun parse(tag: String): Version? {
                val match = PATTERN.find(tag) ?: return null
                val (major, minor, patch) = match.destructured
                val commit = match.groupValues.last().toIntOrNull() ?: 0
                return Version(major.toInt(), minor.toInt(), patch.toInt(), commit)
            }
        }
    }

    /** What one release changed, as its notes on GitHub say. */
    data class Change(val version: Version, val notes: String, val pageUrl: String)

    /** The newest release, and the changes of every release newer than this one, newest first. */
    data class Release(
        val version: Version,
        val filename: String,
        val url: String,
        val digest: String,
        val pageUrl: String,
        val changes: List<Change>,
        val sizeBytes: Long? = null,
    )

    @Serializable
    data class GitHubRelease(
        @SerialName("tag_name") val tagName: String,
        val assets: List<GitHubAsset>,
        val body: String? = null,
        @SerialName("html_url") val htmlUrl: String = "",
    )

    @Serializable
    data class GitHubAsset(
        val name: String,
        @SerialName("browser_download_url") val browserDownloadUrl: String,
        val digest: String,
        val size: Long = 0L,
    )

    sealed interface DownloadProgress {
        data class Determinate(val downloadedBytes: Long, val totalBytes: Long) : DownloadProgress {
            val fraction: Float
                get() = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)

            val percent: Int
                get() = (fraction * PERCENT_SCALE).toInt().coerceIn(0, PERCENT_SCALE)
        }

        data class Indeterminate(val downloadedBytes: Long) : DownloadProgress
    }

    sealed interface InstallProgress {
        data object Idle : InstallProgress

        data class Downloading(val release: Release, val progress: DownloadProgress) : InstallProgress

        data class Verifying(val release: Release) : InstallProgress

        data class Installing(val release: Release) : InstallProgress
    }

    private val _installProgress = MutableStateFlow<InstallProgress>(InstallProgress.Idle)
    val installProgress: StateFlow<InstallProgress> = _installProgress.asStateFlow()

    private lateinit var latestRelease: Release
    private var fetchedAt = 0L

    sealed interface CheckResult {
        data object UpToDate : CheckResult

        data class Available(val release: Release) : CheckResult

        data class Failed(val message: String) : CheckResult
    }

    private class UpdateCheckException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private fun showToast(message: CharSequence, long: Boolean = false) =
        Toast.makeText(
                appContext,
                message,
                if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
            )
            .show()

    /** The newer release to offer when asked from Settings; otherwise a toast says why there is none. */
    suspend fun checkForOffer(): Release? =
        when (val result = check()) {
            is Available -> result.release
            is UpToDate -> {
                showToast(appContext.getString(R.string.update_latest_installed))
                null
            }
            is Failed -> {
                showToast(result.message, long = true)
                null
            }
        }

    fun isCheckForUpdatesEnabled(): Boolean = ShizukuSettings.isCheckForUpdatesEnabled()

    /** The newer release, if the home card has not offered it yet. */
    suspend fun newOffer(): Release? {
        val lastPromptedVersion =
            Version.parse(ShizukuSettings.getLastPromptedVersion()) ?: Version.parse(getVersionName()) ?: return null
        val result = check()
        return (result as? Available)?.release?.takeIf { it.version > lastPromptedVersion }
    }

    /** Recorded separately from the home card's prompt, and only after the post succeeds. */
    suspend fun checkAndNotify(): Boolean {
        if (!isCheckForUpdatesEnabled()) {
            UpdateNotifier.cancel(appContext)
            return false
        }

        return when (val result = check()) {
            is Available -> notifyOnce(result.release)
            is UpToDate -> {
                UpdateNotifier.cancel(appContext)
                false
            }
            is Failed -> false
        }
    }

    private fun notifyOnce(release: Release): Boolean {
        val version = release.version.toString()
        val lastNotified = Version.parse(ShizukuSettings.getLastNotifiedUpdate())
        val posted =
            (lastNotified == null || release.version > lastNotified) && UpdateNotifier.notify(appContext, version)
        if (posted) ShizukuSettings.setLastNotifiedUpdate(version)
        return posted
    }

    // Every failure is a result here, by design: the cause of one worth showing is an UpdateCheckException.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun check(): CheckResult =
        try {
            val current = Version.parse(getVersionName())
            val latest = fetchLatestRelease()
            if (current == null || latest.version <= current) UpToDate else CheckResult.Available(latest)
        } catch (e: UpdateCheckException) {
            CheckResult.Failed(e.message ?: appContext.getString(R.string.update_check_failed))
        } catch (e: Exception) {
            CheckResult.Failed(appContext.getString(R.string.update_check_failed))
        }

    fun updateLastPromptedVersion(release: Release) = ShizukuSettings.setLastPromptedVersion(release.version.toString())

    /** A failed install must not spend the prompt, or the update never comes back. */
    fun clearPromptedVersion() {
        Log.event(UpdateEvent(OFFER_HANDED_BACK))
        ShizukuSettings.setLastPromptedVersion("")
    }

    /** Installs [release], the one the user confirmed after reading its changes. */
    suspend fun update(release: Release) {
        if (_installProgress.value != InstallProgress.Idle) return
        _installProgress.value =
            InstallProgress.Downloading(release, downloadProgressOf(downloadedBytes = 0L, totalBytes = release.sizeBytes))
        try {
            val apk = prepareApk(release)
            when {
                apk == null -> clearPromptedVersion()
                // The server installs without a dialog; the session installer always asks.
                installWithShizuku(release, apk) -> {
                    Log.event(UpdateEvent(INSTALLED_THROUGH_SERVER))
                    UpdateNotifier.cancel(appContext)
                    showToast(appContext.getString(R.string.update_success))
                }
                else ->
                    appContext.installPackage(apk) { isSuccess, _ ->
                        showToast(
                            appContext.getString(if (isSuccess) R.string.update_success else R.string.update_failed)
                        )
                        if (isSuccess) UpdateNotifier.cancel(appContext)
                        if (!isSuccess) clearPromptedVersion()
                    }
            }
        } finally {
            _installProgress.value = InstallProgress.Idle
        }
    }

    private suspend fun prepareApk(release: Release): File? {
        val downloaded =
            release.download()
                ?: run {
                    showToast(appContext.getString(R.string.update_download_failed))
                    return null
                }
        _installProgress.value = InstallProgress.Installing(release)
        return asThisPackage(downloaded)
            ?: run {
                showToast(appContext.getString(R.string.update_failed))
                null
            }
    }

    // The repackaging libraries throw whatever their parsers meet; any failure means there is nothing to install.
    @Suppress("TooGenericExceptionCaught")
    private fun asThisPackage(apk: File): File? {
        val pm = appContext.packageManager
        val apkPackageName = pm.getPackageArchiveInfo(apk.path, 0)?.packageName
        if (app.packageName == apkPackageName) return apk
        return try {
            // Rebuilding resets the label, which would undo the name chosen when hiding.
            apk.changePackageName(
                app.packageName,
                displayName =
                    displayNameToKeep(
                        currentLabel = app.applicationInfo.loadLabel(pm).toString(),
                        appName = appContext.getString(R.string.app_name),
                    ),
            )
        } catch (e: Exception) {
            Log.event(UpdateEvent(REBUILD_FAILED, ErrorClass.of(e)))
            null
        }
    }

    /** Over stdin (`-S` size), leaving no copy behind; `-d` allows going back to a release. False on any failure. */
    // A remote process: its calls are binder calls, which rethrow whatever the server threw.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun installWithShizuku(release: Release, apk: File): Boolean =
        withContext(Dispatchers.IO) {
            _installProgress.value = InstallProgress.Installing(release)
            val process =
                newShellProcess(selfInstallCommand(apk.length(), UserHandleCompat.myUserId()))
                    ?: return@withContext false

            try {
                process.outputStream.use { out -> apk.inputStream().use { it.copyTo(out) } }
                val output = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()

                val installed = output.contains("Success")
                if (!installed) Log.event(UpdateEvent(SERVER_REFUSED))
                installed
            } catch (e: Exception) {
                Log.event(UpdateEvent(SERVER_FAILED, ErrorClass.of(e)))
                false
            } finally {
                val _ = runCatching { process.destroy() }
            }
        }

    /** GitHub allows 60 unauthenticated requests an hour, and the home screen asks on every visit. */
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private const val HTTP_TOO_MANY_REQUESTS = 429

    private const val MAX_RATE_LIMIT_WAIT_MINUTES = 120L

    private const val RELEASES_URL = "https://api.github.com/repos/kasimeka/kirizuku/releases"

    private suspend fun fetchLatestRelease(useCache: Boolean = true): Release =
        withContext(Dispatchers.IO) {
            if (useCache && ::latestRelease.isInitialized && System.currentTimeMillis() - fetchedAt < CACHE_TTL_MS) {
                return@withContext latestRelease
            }

            try {
                requestLatestRelease().also {
                    latestRelease = it
                    fetchedAt = System.currentTimeMillis()
                }
            } catch (e: UpdateCheckException) {
                throw e
            } catch (e: IOException) {
                throw UpdateCheckException(appContext.getString(R.string.update_check_offline), e)
            }
        }

    private fun requestLatestRelease(): Release {
        val body =
            SimpleHttp.get(url = RELEASES_URL, headers = mapOf("Accept" to "application/vnd.github+json"))
                .use(::releaseListBody)
        return offerFrom(decodeReleases(body), installed = Version.parse(getVersionName()))
            ?: throw UpdateCheckException(appContext.getString(R.string.update_check_no_release))
    }

    private fun releaseListBody(response: SimpleHttp.Response): String {
        if (response.isSuccessful) return response.string()
        // A rate limit answers with an object instead of the release list.
        val message =
            if (response.code == HttpURLConnection.HTTP_FORBIDDEN || response.code == HTTP_TOO_MANY_REQUESTS) {
                rateLimitMessage(response)
            } else {
                appContext.getString(R.string.update_check_http_error, response.code)
            }
        throw UpdateCheckException(message)
    }

    private fun decodeReleases(body: String): List<GitHubRelease> =
        try {
            json.decodeFromString<List<GitHubRelease>>(body)
        } catch (e: SerializationException) {
            throw UpdateCheckException(appContext.getString(R.string.update_check_failed), e)
        }

    private fun rateLimitMessage(response: SimpleHttp.Response): String {
        val minutes =
            response.header("X-RateLimit-Reset")?.toLongOrNull()?.let { resetSeconds ->
                TimeUnit.MILLISECONDS.toMinutes(TimeUnit.SECONDS.toMillis(resetSeconds) - System.currentTimeMillis())
            }
        return if (minutes != null && minutes in 1L..MAX_RATE_LIMIT_WAIT_MINUTES) {
            appContext.getString(R.string.update_check_rate_limited_minutes, minutes)
        } else {
            appContext.getString(R.string.update_check_rate_limited)
        }
    }

    private const val DOWNLOAD_BUFFER_BYTES = 8 * 1024
    private const val PROGRESS_STEP_BYTES = 64 * 1024L
    private const val PERCENT_SCALE = 100

    /** Null when the fetch fails or the digest does not match. */
    private suspend fun Release.download(): File? =
        withContext(Dispatchers.IO) {
            val apkFile = File(appContext.cacheDir, filename)
            val sha256 = MessageDigest.getInstance("SHA-256")
            try {
                SimpleHttp.get(url).use { response ->
                    if (!response.isSuccessful) {
                        Log.event(UpdateEvent(DOWNLOAD_FAILED))
                        return@withContext null
                    }
                    val totalBytes = response.contentLength ?: sizeBytes
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var downloaded = 0L
                    var lastReported = 0L
                    _installProgress.value =
                        InstallProgress.Downloading(this@download, downloadProgressOf(0L, totalBytes))
                    apkFile.outputStream().use { out ->
                        response.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                                sha256.update(buffer, 0, read)
                                downloaded += read
                                if (downloaded - lastReported >= PROGRESS_STEP_BYTES) {
                                    lastReported = downloaded
                                    _installProgress.value =
                                        InstallProgress.Downloading(
                                            this@download,
                                            downloadProgressOf(downloaded, totalBytes),
                                        )
                                }
                            }
                        }
                    }
                    _installProgress.value =
                        InstallProgress.Downloading(this@download, downloadProgressOf(downloaded, totalBytes))
                }
            } catch (e: IOException) {
                Log.event(UpdateEvent(DOWNLOAD_FAILED, ErrorClass.of(e)))
                return@withContext null
            }

            _installProgress.value = InstallProgress.Verifying(this@download)
            val actualDigest = "sha256:" + sha256.digest().joinToString("") { "%02x".format(it) }
            if (actualDigest == digest) {
                apkFile
            } else {
                Log.event(UpdateEvent(DIGEST_MISMATCH))
                null
            }
        }
}

/**
 * Updates kirizuku for [userId], the user it runs in, and no other: without `--user`, `pm install` installs for every
 * user on the phone, putting kirizuku in profiles and users that never had it.
 */
internal fun selfInstallCommand(size: Long, userId: Int): String = "pm install -r -d --user $userId -S $size"

// A phone a year behind still gets a list it can read through, and the dialog's memory stays bounded.
private const val MAX_CHANGES = 10
private const val MAX_NOTES_CHARS = 8_000

/**
 * The newest release with an APK, carrying the notes of every release since [installed]; just its own when the
 * installed version is unknown. Null when no release has an APK.
 */
internal fun offerFrom(
    releases: List<UpdateHelper.GitHubRelease>,
    installed: UpdateHelper.Version?,
): UpdateHelper.Release? {
    val newest = releases.mapNotNull(::installable).maxByOrNull { it.version } ?: return null
    val changes =
        releases
            .mapNotNull { release -> UpdateHelper.Version.parse(release.tagName)?.let { it to release } }
            .filter { (version, _) ->
                version <= newest.version && (if (installed == null) version == newest.version else version > installed)
            }
            .sortedByDescending { (version, _) -> version }
            .take(MAX_CHANGES)
            .map { (version, release) ->
                UpdateHelper.Change(version, release.body.orEmpty().trim().take(MAX_NOTES_CHARS), release.htmlUrl)
            }
    return newest.copy(changes = changes)
}

private fun installable(release: UpdateHelper.GitHubRelease): UpdateHelper.Release? {
    val version = UpdateHelper.Version.parse(release.tagName) ?: return null
    // The debug APK is listed first and is signed with a different key.
    val asset =
        release.assets.firstOrNull { it.name.endsWith(".apk") && !it.name.endsWith("-debug.apk") }
            ?: release.assets.firstOrNull { it.name.endsWith(".apk") }
            ?: return null
    return UpdateHelper.Release(
        version = version,
        filename = asset.name,
        url = asset.browserDownloadUrl,
        digest = asset.digest,
        pageUrl = release.htmlUrl,
        changes = emptyList(),
        sizeBytes = asset.size.takeIf { it > 0L },
    )
}

internal fun downloadProgressOf(downloadedBytes: Long, totalBytes: Long?): UpdateHelper.DownloadProgress {
    val safeDownloaded = downloadedBytes.coerceAtLeast(0L)
    val knownTotal = totalBytes?.takeIf { it > 0L }
    return if (knownTotal != null) {
        UpdateHelper.DownloadProgress.Determinate(safeDownloaded.coerceAtMost(knownTotal), knownTotal)
    } else {
        UpdateHelper.DownloadProgress.Indeterminate(safeDownloaded)
    }
}

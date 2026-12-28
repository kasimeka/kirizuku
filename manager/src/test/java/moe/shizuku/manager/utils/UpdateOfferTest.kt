package moe.shizuku.manager.utils

import moe.shizuku.manager.utils.UpdateHelper.GitHubAsset
import moe.shizuku.manager.utils.UpdateHelper.GitHubRelease
import moe.shizuku.manager.utils.UpdateHelper.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The offer installs the newest release, and the dialog shows what every release since this one changed. */
class UpdateOfferTest {

    private fun release(tag: String, notes: String? = "notes for $tag", apk: Boolean = true) =
        GitHubRelease(
            tagName = tag,
            assets =
                if (apk) listOf(GitHubAsset("kirizuku-$tag.apk", "https://example.com/$tag.apk", "sha256:00"))
                else emptyList(),
            body = notes,
            htmlUrl = "https://github.com/kasimeka/kirizuku/releases/tag/$tag",
        )

    private fun offer(releases: List<GitHubRelease>, installed: Version?) =
        offerFrom(releases, installed, InstallKind.HiddenCopy)

    private val v150 = Version.parse("v1.5.0")

    @Test
    fun `the newest release is offered with the notes of each release since the installed one, newest first`() {
        val offer = offer(listOf(release("v1.5.0"), release("v1.6.0"), release("v1.5.1")), installed = v150)!!

        assertEquals("1.6.0", offer.version.toString())
        assertEquals("https://github.com/kasimeka/kirizuku/releases/tag/v1.6.0", offer.pageUrl)
        assertEquals(listOf("1.6.0", "1.5.1"), offer.changes.map { it.version.toString() })
        assertEquals("notes for v1.6.0", offer.changes.first().notes)
    }

    @Test
    fun `a release without an APK still says what it changed, but is not the one installed`() {
        val offer = offer(listOf(release("v1.6.0"), release("v1.6.1", apk = false)), installed = v150)!!

        assertEquals("1.6.0", offer.version.toString())
        assertEquals(listOf("1.6.0"), offer.changes.map { it.version.toString() })
    }

    @Test
    fun `an unknown installed version gets only the newest release's notes`() {
        val offer = offer(listOf(release("v1.5.0"), release("v1.6.0")), installed = null)!!

        assertEquals(listOf("1.6.0"), offer.changes.map { it.version.toString() })
    }

    @Test
    fun `missing notes are empty, and long ones are cut`() {
        val offer =
            offer(listOf(release("v1.6.0", notes = null), release("v1.5.1", notes = "x".repeat(20_000))), v150)!!

        assertEquals("", offer.changes[0].notes)
        assertEquals(8_000, offer.changes[1].notes.length)
    }

    @Test
    fun `at most ten releases' notes are kept`() {
        val releases = (1..15).map { release("v1.5.$it") }

        assertEquals(10, offer(releases, v150)!!.changes.size)
    }

    @Test
    fun `no release with an APK means nothing to offer`() {
        assertNull(offer(listOf(release("v1.6.0", apk = false)), v150))
    }

    @Test
    fun `download progress is determinate when total size is known and clamped to bounds`() {
        val mid = downloadProgressOf(downloadedBytes = 250L, totalBytes = 1000L)
        assertEquals(UpdateHelper.DownloadProgress.Determinate(250L, 1000L), mid)
        assertEquals(25, (mid as UpdateHelper.DownloadProgress.Determinate).percent)

        val over = downloadProgressOf(downloadedBytes = 1500L, totalBytes = 1000L)
        assertEquals(UpdateHelper.DownloadProgress.Determinate(1000L, 1000L), over)
        assertEquals(100, (over as UpdateHelper.DownloadProgress.Determinate).percent)
    }

    @Test
    fun `download progress is indeterminate when total size is missing or non-positive`() {
        assertEquals(UpdateHelper.DownloadProgress.Indeterminate(512L), downloadProgressOf(512L, null))
        assertEquals(UpdateHelper.DownloadProgress.Indeterminate(512L), downloadProgressOf(512L, 0L))
        assertEquals(UpdateHelper.DownloadProgress.Indeterminate(0L), downloadProgressOf(-5L, -1L))
    }
}

package moe.shizuku.manager.move

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import moe.shizuku.manager.utils.InstallKind
import moe.shizuku.manager.utils.UpdateHelper.GitHubAsset
import moe.shizuku.manager.utils.UpdateHelper.GitHubRelease
import moe.shizuku.manager.utils.UpdateHelper.Version
import moe.shizuku.manager.utils.offerFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val NEW_ID = "com.example.kirizuku"
private val SHA = "ab".repeat(32)

/** What is offered when a release is an app of another package id. */
class MoveMarkerTest {
    private val releaseKey = newKey()
    private val original = InstallKind.Original(releaseKey.public)

    private fun newKey(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun marker(
        tag: String = "4.0.0",
        apk: String = "kirizuku-v4.0.0.apk",
        key: KeyPair = releaseKey,
        signedId: String = NEW_ID,
    ): String {
        val signature =
            Signature.getInstance("SHA256withRSA").run {
                initSign(key.private)
                update("kirizuku-move 1 $signedId $tag $apk $SHA".encodeToByteArray())
                Base64.getEncoder().encodeToString(sign())
            }
        return "<!-- kirizuku-move 1 $NEW_ID $tag $apk $SHA $signature -->"
    }

    private fun release(tag: String, notes: String, apk: String = "kirizuku-v$tag.apk") =
        GitHubRelease("v$tag", listOf(GitHubAsset(apk, "https://example.com/$apk", "sha256:$SHA", 5)), notes)

    private fun offer(vararg releases: GitHubRelease, to: InstallKind = original) =
        offerFrom(releases.toList(), Version.parse("3.0.0"), to)

    @Test
    fun `a signed marker offers the move, and the notes do not show it`() {
        val offer = offer(release("4.0.0", "On 2.x?\n${marker()}\nMore"))!!

        assertEquals(NEW_ID, offer.move?.packageName)
        assertEquals("On 2.x?\n\nMore", offer.changes.single().notes)
        assertEquals(
            NewApp(NEW_ID, "4.0.0", "kirizuku-v4.0.0.apk", SHA, "https://example.com/kirizuku-v4.0.0.apk", 5),
            offer.newApp(),
        )
    }

    @Test
    fun `a marker that anyone could have written offers nothing`() {
        assertNull(offer(release("4.0.0", marker(key = newKey()))))
        assertNull(offer(release("4.0.0", marker(signedId = "com.example.other"))))
        assertNull(offer(release("4.0.0", marker().replace(SHA, "cd".repeat(32)))))
    }

    @Test
    fun `a marker for another version or APK offers nothing`() {
        assertNull(offer(release("4.0.1", marker())))
        assertNull(offer(release("4.0.0", marker(apk = "other.apk"))))
        val other = GitHubAsset("kirizuku-v4.0.0.apk", "https://example.com/x", "sha256:${"cd".repeat(32)}")
        assertNull(offer(GitHubRelease("v4.0.0", listOf(other), marker())))
    }

    @Test
    fun `without a marker, the newest release of this id is offered`() {
        val offer = offer(release("4.0.0", "no marker"), release("3.1.0", "ordinary"))!!

        assertEquals("3.1.0", offer.version.toString())
        assertNull(offer.move)
    }

    @Test
    fun `of releases with both ids, the newest is offered`() {
        val both = arrayOf(release("3.1.0", "ordinary"), release("4.0.0", marker()))

        assertEquals("4.0.0", offer(*both)!!.version.toString())
    }

    @Test
    fun `a hidden copy keeps its id and gets every release as an update`() {
        val offer = offer(release("4.0.0", marker()), to = InstallKind.HiddenCopy)!!

        assertEquals("4.0.0", offer.version.toString())
        assertNull(offer.move)
    }
}

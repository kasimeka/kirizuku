package moe.shizuku.manager.move

import java.security.GeneralSecurityException
import java.security.PublicKey
import java.security.Signature
import java.util.Base64
import moe.shizuku.manager.utils.UpdateHelper.Version

/**
 * What the notes of a release say of an app with another package id: that it takes the place of this one. Signed with
 * the release key, as anyone who can edit a release could write one. `scripts/move-marker.sh` makes it.
 */
data class MoveMarker(val packageName: String, val version: Version, val apkName: String, val sha256: String)

private const val FORMAT = "kirizuku-move 1"
private val MARKER =
    Regex("""<!-- ($FORMAT ([A-Za-z][\w.]+) (\d+\.\d+\.\d+) (\S+\.apk) ([0-9a-f]{64})) ([A-Za-z0-9+/=]+) -->""")

private const val SIGNED = 1
private const val PACKAGE = 2
private const val TAG = 3
private const val APK = 4
private const val SHA256 = 5
private const val SIGNATURE = 6

fun moveMarkerIn(notes: String, releaseKey: PublicKey): MoveMarker? =
    MARKER.findAll(notes).firstNotNullOfOrNull { match ->
        val group = match.groupValues
        Version.parse(group[TAG])
            ?.takeIf { isSigned(group[SIGNED], group[SIGNATURE], releaseKey) }
            ?.let { MoveMarker(group[PACKAGE], it, group[APK], group[SHA256]) }
    }

private fun isSigned(text: String, signature: String, key: PublicKey): Boolean =
    try {
        Signature.getInstance("SHA256with${key.algorithm}").run {
            initVerify(key)
            update(text.encodeToByteArray())
            verify(Base64.getDecoder().decode(signature))
        }
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

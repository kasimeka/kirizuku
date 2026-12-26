package moe.shizuku.stub

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/** The app of one extension: hands kirizuku what it was opened with, and which extension it stands for. */
@SuppressLint("Registered") // Declared in the manifest generated on device for the extension's APK.
class StubExtensionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val declared =
            packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA).metaData ?: Bundle.EMPTY
        val target = declared.getString(StubForwarding.TARGET_META_DATA)
        val extension = declared.getString(EXTENSION_META_DATA)
        if (target != null && extension != null) {
            try {
                startActivity(handedOver(target, extension))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, declared.getString(NO_HOST_META_DATA), Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    /** Of the flags only the leave to read goes along: the files are this app's to pass on, and nothing else is. */
    private fun handedOver(target: String, extension: String): Intent =
        Intent(intent)
            .setComponent(ComponentName(target, HOST_ACTIVITY))
            .setFlags(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTENSION_EXTRA, extension)
            .apply {
                selector = null
                // One recents entry for each extension: the platform tells documents apart by their data.
                if (action == Intent.ACTION_MAIN) data = Uri.fromParts(EXTENSION_SCHEME, extension, null)
            }

    // The manager's ExtensionAppApk.kt and ExtensionOpenActivity.kt have the same names.
    private companion object {
        const val EXTENSION_META_DATA = "moe.shizuku.stub.extension"
        const val NO_HOST_META_DATA = "moe.shizuku.stub.no_host"
        const val HOST_ACTIVITY = "moe.shizuku.manager.ext.app.ExtensionOpenActivity"
        const val EXTENSION_EXTRA = "moe.shizuku.manager.extra.EXTENSION"
        const val EXTENSION_SCHEME = "kirizuku-extension"
    }
}

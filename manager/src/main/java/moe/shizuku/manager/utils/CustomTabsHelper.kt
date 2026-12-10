package moe.shizuku.manager.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.shizuku.manager.R
import rikka.core.util.ClipboardUtils
import rikka.html.text.HtmlCompat

object CustomTabsHelper {

    private fun launchHelp(context: Context, uri: Uri): Boolean {
        val customTabsIntent = CustomTabsIntent.Builder().setShowTitle(true).build()
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_YES) > 0
        val url = uri.buildUpon().apply { if (night) appendQueryParameter("night", "1") }.build()
        return try {
            customTabsIntent.launchUrl(context, url)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    fun launchUrlOrCopy(context: Context, url: String) {
        val uri = url.toUri()
        if (launchHelp(context, uri)) return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).setData(uri))
        } catch (
            // No browser at all: the link is copied instead.
            @Suppress("TooGenericExceptionCaught") ignored: Throwable) {
            try {
                ClipboardUtils.put(context, url)
                val _ =
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.dialog_cannot_open_browser_title)
                        .setMessage(HtmlCompat.fromHtml(context.getString(R.string.toast_copied_to_clipboard)))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
            } catch (
                // Nothing more can be offered.
                @Suppress("TooGenericExceptionCaught") ignoredToo: Throwable) {}
        }
    }
}

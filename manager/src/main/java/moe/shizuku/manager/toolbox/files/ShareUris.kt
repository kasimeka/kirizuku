package moe.shizuku.manager.toolbox.files

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri

/** The one type that covers all of [types], as wide as it has to be. */
internal fun commonType(types: List<String>): String {
    val families = types.map { it.substringBefore('/') }.distinct()
    return types.distinct().singleOrNull() ?: families.singleOrNull()?.let { "$it/*" } ?: "*/*"
}

/** A choice of the apps that take all of [uris], which may then read them. */
internal fun shareChooser(context: Context, uris: List<Uri>): Intent {
    val send =
        if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
    // The chooser passes on the right to read only what is in the clip.
    send.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    send
        .setType(commonType(uris.map { context.contentResolver.getType(it) ?: "*/*" }))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // An extension here may be the one that takes them.
    handedOut.add(uris.map { it.toString() })
    return Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

internal fun shareUris(context: Context, uris: List<Uri>) = context.startActivity(shareChooser(context, uris))

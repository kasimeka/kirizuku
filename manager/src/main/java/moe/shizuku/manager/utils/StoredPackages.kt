package moe.shizuku.manager.utils

import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredFiles

/** In the app's files, and in its assets when the build brings its own key. */
internal const val KEYSTORE_NAME = "signing-key.bks"

/** A hidden copy is updated under this key, so it stays with the install that made it. */
internal val STORED_SIGNING_KEY = StoredFiles(KEYSTORE_NAME, Area.CREDENTIAL, Keeping.MOMENTARY)

internal val STORED_STUB = StoredFiles("stub.apk", Area.CREDENTIAL, Keeping.MOMENTARY)

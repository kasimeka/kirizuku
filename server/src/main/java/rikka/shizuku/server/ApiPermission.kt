package rikka.shizuku.server

import android.content.pm.PackageManager
import rikka.shizuku.server.util.Android17Compat

/** Whether the platform holds the API permission granted to [uid] now; null when it cannot be told. */
internal fun isApiGranted(uid: Int): Boolean? =
    Android17Compat.answeredPermission(ServerConstants.PERMISSION, uid)?.let { it == PackageManager.PERMISSION_GRANTED }

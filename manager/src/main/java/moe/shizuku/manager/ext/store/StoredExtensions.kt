package moe.shizuku.manager.ext.store

import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredFiles
import moe.shizuku.manager.storage.StoredPreferences

// The extensions library stores these three itself, under these names.

internal val STORED_EXTENSIONS = StoredFiles("extensions", Area.CREDENTIAL, Keeping.KEPT)

/** Which extensions are on, and where each one is updated from. The manifests it keeps are read again when missing. */
internal val STORED_EXTENSION_LIST =
    StoredPreferences("lua_extensions", Area.CREDENTIAL, listOf(KeyRule.Prefix("meta_", Keeping.MOMENTARY)))

internal val STORED_EXTENSION_GRANTS = StoredPreferences("ext_permissions", Area.CREDENTIAL)

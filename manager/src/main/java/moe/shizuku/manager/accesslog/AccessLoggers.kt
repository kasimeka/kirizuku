package moe.shizuku.manager.accesslog

import android.content.Context
import androidx.core.content.edit
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.mayKeep
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.file
import moe.shizuku.manager.storage.open

/** Which extensions keep the log going, by their ids. */
internal val STORED_ACCESS_LOGGERS =
    StoredPreferences("ext_access_loggers", Area.CREDENTIAL, listOf(KeyRule.Keys(setOf(GAP), Keeping.MOMENTARY)))

/** No extension's id. Set while nobody keeps a log that was begun. */
private const val GAP = ":gap"

/** The log is kept only for these, and for as long as the user allows it. */
internal object AccessLoggers {
    fun noteGap(context: Context) = STORED_ACCESS_LOGGERS.open(context).edit { putBoolean(GAP, true) }

    /** Whether nobody kept the log until now. */
    fun endGap(context: Context): Boolean {
        val stored = STORED_ACCESS_LOGGERS.open(context)
        val isGap = stored.contains(GAP)
        if (isGap) stored.edit { remove(GAP) }
        return isGap
    }

    fun set(context: Context, id: ExtensionId) {
        STORED_ACCESS_LOGGERS.open(context).edit { putBoolean(id.value, true) }
        AccessLogService.refresh(context)
    }

    fun clear(context: Context, id: ExtensionId) {
        STORED_ACCESS_LOGGERS.open(context).edit { remove(id.value) }
        AccessLogService.refresh(context)
    }

    /** With the last extension that could show the log goes the log. */
    fun forget(context: Context, id: ExtensionId) {
        clear(context, id)
        val isShown =
            ExtensionHost.listToolboxItems(context).any {
                val manifest = it.extension.manifest
                manifest.id != id && Capability.ACCESS_LOG in manifest.capabilities
            }
        if (!isShown && STORED_ACCESS_LOG.file(context).exists()) {
            AccessLog.store(context).clear(System.currentTimeMillis())
        }
    }

    fun isSetBy(context: Context, id: ExtensionId): Boolean = id in active(context)

    /** Each with whether it has the hook for news. */
    fun active(context: Context): Map<ExtensionId, Boolean> =
        STORED_ACCESS_LOGGERS.open(context)
            .all
            .keys
            .mapNotNull(ExtensionId::parse)
            .filter { mayKeep(context, it, Capability.ACCESS_LOG) }
            .associateWith { ExtensionHost.find(it, context)?.manifest?.hooks?.onFirstAccess == true }
}

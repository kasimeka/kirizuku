package moe.shizuku.manager.settings

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.accesslog.STORED_ACCESS_LOG
import moe.shizuku.manager.accesslog.STORED_ACCESS_LOGGERS
import moe.shizuku.manager.adb.STORED_ADB_KEY
import moe.shizuku.manager.authorization.STORED_ROOT_GRANTS
import moe.shizuku.manager.ext.app.STORED_APP_OFFERS
import moe.shizuku.manager.ext.app.STORED_EXTENSION_APPS
import moe.shizuku.manager.ext.cap.ExtensionPrefs
import moe.shizuku.manager.ext.cap.STORED_EXTENSION_DATA
import moe.shizuku.manager.ext.foreground.STORED_FOREGROUND
import moe.shizuku.manager.ext.introduction.STORED_INTRODUCTIONS
import moe.shizuku.manager.ext.server.STORED_SERVER_EVENTS
import moe.shizuku.manager.ext.settings.STORED_SETTING_HOLDS
import moe.shizuku.manager.ext.settings.STORED_SETTING_WATCHERS
import moe.shizuku.manager.ext.shortcuts.STORED_SHORTCUTS
import moe.shizuku.manager.ext.shortcuts.STORED_SYSTEM_ACTIONS
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.STORED_EXTENSIONS
import moe.shizuku.manager.ext.store.STORED_EXTENSION_GRANTS
import moe.shizuku.manager.ext.store.STORED_EXTENSION_LIST
import moe.shizuku.manager.ext.store.STORED_UPDATE_OFFERS
import moe.shizuku.manager.ext.stored.STORED_EXTENSION_FILES
import moe.shizuku.manager.log.STORED_LOG
import moe.shizuku.manager.log.STORED_LOG_FILES
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.Hiding
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.manage.RotationLock
import moe.shizuku.manager.manage.WifiFirewall
import moe.shizuku.manager.move.STORED_MOVE
import moe.shizuku.manager.profiles.ConnectedApps
import moe.shizuku.manager.profiles.ProfileCrossings
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.storage.AndroidFiles
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.BackupArchive
import moe.shizuku.manager.storage.Destination
import moe.shizuku.manager.storage.ReadBackup
import moe.shizuku.manager.storage.ReadOutcome
import moe.shizuku.manager.storage.Receipt
import moe.shizuku.manager.storage.Refusal
import moe.shizuku.manager.storage.StoredItem
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.toolbox.accessibility.STORED_KEEP_ALIVE
import moe.shizuku.manager.toolbox.activities.ACTIVITIES_KEY_RULES
import moe.shizuku.manager.toolbox.autostart.STORED_AUTOSTART
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold
import moe.shizuku.manager.toolbox.log.Logcat
import moe.shizuku.manager.toolbox.log.STORED_RECORDINGS
import moe.shizuku.manager.toolbox.shell.STORED_BOOKMARKS
import moe.shizuku.manager.toolbox.shell.STORED_HISTORY
import moe.shizuku.manager.utils.STORED_SIGNING_KEY
import moe.shizuku.manager.utils.STORED_STUB
import moe.shizuku.manager.worker.UpdateCheckWorker

/** The file that most features keep their settings in, with what each of them stores there for the moment only. */
internal val STORED_SETTINGS =
    StoredPreferences(
        ShizukuSettings.NAME,
        Area.DEVICE,
        ShizukuSettings.KEY_RULES +
            Hiding.KEY_RULES +
            RotationLock.KEY_RULES +
            ForceDarkHold.KEY_RULES +
            ACTIVITIES_KEY_RULES,
    )

/** What a user would call a group of [items]. */
internal enum class BackupPart(@StringRes val label: Int, val items: List<StoredItem>) {
    SETTINGS(R.string.settings, listOf(STORED_SETTINGS, STORED_KEEP_ALIVE)),
    EXTENSIONS(
        R.string.tab_toolbox,
        listOf(
            STORED_EXTENSION_LIST,
            STORED_EXTENSIONS,
            STORED_EXTENSION_DATA,
            STORED_EXTENSION_FILES,
            STORED_EXTENSION_GRANTS,
            STORED_SHORTCUTS,
            STORED_FOREGROUND,
            STORED_SERVER_EVENTS,
            STORED_SETTING_HOLDS,
            STORED_SETTING_WATCHERS,
            STORED_ACCESS_LOGGERS,
            STORED_SYSTEM_ACTIONS,
            STORED_UPDATE_OFFERS,
            STORED_APP_OFFERS,
            STORED_INTRODUCTIONS,
            STORED_EXTENSION_APPS,
        ),
    ),
    SHELL(R.string.backup_part_shell, listOf(STORED_BOOKMARKS, STORED_HISTORY)),
    AUTOSTART(R.string.backup_part_autostart, listOf(STORED_AUTOSTART)),
    LOGS(R.string.backup_part_logs, listOf(STORED_LOG, STORED_RECORDINGS)),
    PAIRING(R.string.notification_channel_adb_pairing, listOf(STORED_ADB_KEY)),
}

/** Everything the app stores: add what a feature starts to store to a [BackupPart], or here when it is never copied. */
internal val STORED_ITEMS: List<StoredItem> =
    BackupPart.entries.flatMap(BackupPart::items) +
        STORED_LOG_FILES +
        STORED_SIGNING_KEY +
        STORED_STUB +
        STORED_MOVE +
        STORED_ROOT_GRANTS +
        STORED_ACCESS_LOG

@StringRes
internal fun Refusal.message(): Int =
    when (this) {
        NOT_A_BACKUP -> R.string.settings_backup_unreadable
        TOO_NEW -> R.string.settings_backup_too_new
        DAMAGED -> R.string.settings_backup_damaged
        TOO_LARGE -> R.string.settings_backup_too_large
    }

/** The app's data in one file that the user keeps, and back from it. */
object AppBackup {
    const val MIME_TYPE = "application/zip"

    private val staging by lazy { StagingFolders(File(ShizukuApplication.appContext.cacheDir, "restoring")) }

    /** Another app can hand over a backup while the user restores one. */
    private val restoring = Any()

    fun fileName(): String = "kirizuku-backup-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.zip"

    /** False when [uri] could not be written. */
    fun export(context: Context, uri: Uri): Boolean =
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { write(context, it, Destination.FILE) } != null
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }

    @Throws(IOException::class)
    fun write(context: Context, out: OutputStream, destination: Destination) {
        ExtensionHost.store(context).listEffective().forEach { ExtensionPrefs(context).use(it.manifest.id) {} }
        archive(context).write(out, destination, BuildConfig.VERSION_NAME)
    }

    /** The names of the items that [write] puts in a backup now. */
    fun carried(context: Context, destination: Destination): Set<String> = archive(context).carried(destination)

    fun read(context: Context, uri: Uri): ReadOutcome =
        try {
            // Twice from the start, as a document cannot be rewound.
            context.contentResolver.openInputStream(uri)?.use { LegacyBackup.read(it, staging.next()) }
                ?: context.contentResolver.openInputStream(uri)?.use { read(context, it, Destination.FILE) }
                ?: ReadOutcome.Refused(NOT_A_BACKUP)
        } catch (_: IOException) {
            ReadOutcome.Refused(DAMAGED)
        } catch (_: SecurityException) {
            ReadOutcome.Refused(DAMAGED)
        }

    fun read(context: Context, input: InputStream, from: Destination): ReadOutcome =
        archive(context).read(input, from, staging.next())

    /** Replaces what the app stores with [backup], and puts the services that follow it back in step. */
    fun restore(context: Context, backup: ReadBackup): Receipt =
        synchronized(restoring) {
            ExtensionHost.closeSessions()
            Logcat.stop()
            val receipt = archive(context).restore(backup)
            ShizukuSettings.updateBootReceiver(context)
            ShizukuSettings.setWatchdog(context, ShizukuSettings.getWatchdog())
            UpdateCheckWorker.schedule(context)
            HidingWatchService.refresh(context)
            ExtensionHost.restored(context)
            // The firewall list is this app's own record; the platform has to be asked to apply it.
            val _ = AppFirewall.reapplyNetworkBlocked(context)
            val _ = WifiFirewall.reapply(context)
            NetworkHold.refresh(context)
            ProfileCrossings.refresh(context)
            ConnectedApps.refresh(context)
            receipt
        }

    /** The parts that [items] of a receipt belong to. */
    fun parts(items: Set<String>): List<Int> =
        BackupPart.entries.filter { part -> part.items.any { it.name in items } }.map(BackupPart::label)

    private fun archive(context: Context) = BackupArchive(STORED_ITEMS, AndroidFiles(context))
}

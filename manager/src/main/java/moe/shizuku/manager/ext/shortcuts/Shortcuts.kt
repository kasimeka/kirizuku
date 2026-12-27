package moe.shizuku.manager.ext.shortcuts

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlin.concurrent.thread
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.ShizukuStateMachine

/** The events that each extension listens for, by its id. */
internal val STORED_SHORTCUTS = StoredPreferences("ext_shortcuts", Area.CREDENTIAL)

/** The delays of the phone's own actions before they were made to wait: another phone has its own. */
internal val STORED_SYSTEM_ACTIONS =
    StoredPreferences("ext_shortcuts_system", Area.CREDENTIAL, listOf(KeyRule.Every(Keeping.PRIVATE)))

/** Which extensions listen for which events. */
internal object Shortcuts {
    fun of(context: Context, id: ExtensionId): Set<ShortcutEvent> =
        eventsOf(STORED_SHORTCUTS.open(context).getStringSet(id.value, null))

    fun set(context: Context, id: ExtensionId, events: Set<ShortcutEvent>) {
        STORED_SHORTCUTS.open(context).edit { putStringSet(id.value, events.map { it.wire }.toSet()) }
        ShortcutService.refresh(context)
        syncSystemActions(context)
    }

    fun clear(context: Context, id: ExtensionId) {
        STORED_SHORTCUTS.open(context).edit { remove(id.value) }
        ShortcutService.refresh(context)
        syncSystemActions(context)
    }

    /** After anything else that decides which extensions run. */
    fun refresh(context: Context) {
        ShortcutService.refresh(context)
        thread(name = "kiri-ext-shortcuts") { syncSystemActions(context) }
    }

    /** Those of extensions that are on. */
    fun active(context: Context): Map<ExtensionId, Set<ShortcutEvent>> =
        STORED_SHORTCUTS.open(context)
            .all
            .mapNotNull { (id, wires) ->
                val extension = ExtensionId.parse(id)?.takeIf { ExtensionHost.isExtensionEnabled(context, id) }
                val events = eventsOf(wires as? Set<*>)
                if (extension != null && events.isNotEmpty()) extension to events else null
            }
            .toMap()

    fun isSystemActionWaiting(context: Context, events: Set<ShortcutEvent>): Boolean =
        SystemAction.entries.any { it.event in events && it.key in STORED_SYSTEM_ACTIONS.open(context) }

    /** Without Shizuku nothing changes, and the next start of it catches up. */
    @Synchronized
    private fun syncSystemActions(context: Context) {
        if (!ShizukuStateMachine.isRunning()) return
        val taken = active(context).values.flatten().toSet()
        val before = STORED_SYSTEM_ACTIONS.open(context)
        SystemAction.entries.forEach { sync(it, it.event in taken, before, ShizukuShell) }
    }
}

internal fun eventsOf(wires: Set<*>?): Set<ShortcutEvent> =
    wires.orEmpty().mapNotNull { ShortcutEvent.parse(it as? String) }.toSet()

internal fun sync(action: SystemAction, isTaken: Boolean, stored: SharedPreferences, shell: Shell) {
    val name = "${action.namespace} ${action.key}"
    val current = shell.output("device_config get $name")?.trim()?.let(SystemAction.Delay::parse) ?: return
    val before = stored.getString(action.key, null)?.let(SystemAction.Delay::parse)
    when (val change = SystemAction.change(current, before, isTaken)) {
        // Written down first: a crash in between must not lose what was there.
        is SystemAction.Change.Wait -> {
            stored.edit(commit = true) { putString(action.key, SystemAction.Delay.wire(change.before)) }
            // Newer Android only lets root do this, and there the phone's own action stays as it is.
            val isWaiting = shell.ok("device_config put $name ${SystemAction.Delay.wire(SystemAction.WAIT)}")
            if (!isWaiting) stored.edit { remove(action.key) }
        }
        is SystemAction.Change.PutBack ->
            if (shell.ok(putBackCommand(name, change.before))) stored.edit { remove(action.key) }
        SystemAction.Change.Forget -> stored.edit { remove(action.key) }
        null -> Unit
    }
}

private fun putBackCommand(name: String, before: SystemAction.Delay): String =
    when (before) {
        SystemAction.Delay.Default -> "device_config delete $name"
        is SystemAction.Delay.Set -> "device_config put $name ${before.ms}"
    }

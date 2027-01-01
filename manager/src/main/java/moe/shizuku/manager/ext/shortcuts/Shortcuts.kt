package moe.shizuku.manager.ext.shortcuts

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlin.concurrent.thread
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.stop.BackgroundPart
import moe.shizuku.manager.stop.StopMark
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

/** Which extensions listen for which events, for as long as the user allows it. */
internal object Shortcuts {
    fun of(context: Context, id: ExtensionId): Set<ShortcutEvent> =
        if (isAllowed(context, id)) eventsOf(STORED_SHORTCUTS.open(context).getStringSet(id.value, null))
        else emptySet()

    fun isAllowed(context: Context, id: ExtensionId): Boolean =
        ExtensionHost.permissions(context).check(id, Capability.SHORTCUTS)

    fun set(context: Context, id: ExtensionId, events: Set<ShortcutEvent>) {
        STORED_SHORTCUTS.open(context).edit { putStringSet(id.value, events.map { it.wire }.toSet()) }
        ShortcutService.refresh(context)
        val _ = syncSystemActions(context)
    }

    fun clear(context: Context, id: ExtensionId) {
        STORED_SHORTCUTS.open(context).edit { remove(id.value) }
        ShortcutService.refresh(context)
        val _ = syncSystemActions(context)
    }

    /** After anything else that decides which extensions run. */
    fun refresh(context: Context) {
        ShortcutService.refresh(context)
        thread(name = "kiri-ext-shortcuts") {
            val _ = syncSystemActions(context)
        }
    }

    /** Those of extensions that are on. */
    fun active(context: Context): Map<ExtensionId, Set<ShortcutEvent>> =
        listening(STORED_SHORTCUTS.open(context).all) {
            ExtensionHost.isExtensionEnabled(context, it.value) && isAllowed(context, it)
        }

    /** Not without Shizuku: [PutBackProcess] ended the waiting. */
    fun isSystemActionWaiting(context: Context, events: Set<ShortcutEvent>): Boolean =
        ShizukuStateMachine.isRunning() &&
            SystemAction.entries.any { it.event in events && delayBefore(context, it) != null }

    /** What the phone's own delay was. Null when the action was not made to wait. */
    fun delayBefore(context: Context, action: SystemAction): SystemAction.Delay? =
        STORED_SYSTEM_ACTIONS.open(context).getString(action.key, null)?.let(SystemAction.Delay::parse)

    /** What had to change. Without Shizuku nothing does, and the next start of it catches up. */
    @Synchronized
    fun syncSystemActions(context: Context): List<SystemAction.Change> {
        if (!ShizukuStateMachine.isRunning()) return emptyList()
        val taken = takenEvents(active(context), ShizukuSettings.getStopMark())
        val before = STORED_SYSTEM_ACTIONS.open(context)
        return SystemAction.entries.mapNotNull { sync(it, it.event in taken, before, ShizukuShell) }
    }
}

/** [stored] has the events of each extension by its id. */
internal fun listening(
    stored: Map<String, *>,
    mayListen: (ExtensionId) -> Boolean,
): Map<ExtensionId, Set<ShortcutEvent>> =
    stored
        .mapNotNull { (id, wires) ->
            val extension = ExtensionId.parse(id)?.takeIf(mayListen)
            val events = eventsOf(wires as? Set<*>)
            if (extension != null && events.isNotEmpty()) extension to events else null
        }
        .toMap()

/** None after a stop, which leaves nobody who would put the phone's own delay back. */
internal fun takenEvents(active: Map<ExtensionId, Set<ShortcutEvent>>, mark: StopMark): Set<ShortcutEvent> =
    if (BackgroundPart.SHORTCUTS.mayRun(mark)) active.values.flatten().toSet() else emptySet()

internal fun eventsOf(wires: Set<*>?): Set<ShortcutEvent> =
    wires.orEmpty().mapNotNull { ShortcutEvent.parse(it as? String) }.toSet()

internal fun sync(
    action: SystemAction,
    isTaken: Boolean,
    stored: SharedPreferences,
    shell: Shell,
): SystemAction.Change? {
    val name = "${action.namespace} ${action.key}"
    val current = shell.output("device_config get $name")?.trim()?.let(SystemAction.Delay::parse) ?: return null
    val before = stored.getString(action.key, null)?.let(SystemAction.Delay::parse)
    val change = SystemAction.change(current, before, isTaken)
    when (change) {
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
    return change
}

private fun putBackCommand(name: String, before: SystemAction.Delay): String =
    when (before) {
        SystemAction.Delay.Default -> "device_config delete $name"
        is SystemAction.Delay.Set -> "device_config put $name ${before.ms}"
    }

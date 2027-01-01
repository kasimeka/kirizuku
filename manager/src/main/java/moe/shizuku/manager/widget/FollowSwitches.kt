package moe.shizuku.manager.widget

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.manage.FirewallChain
import moe.shizuku.manager.manage.HidingLists
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.manage.gate.FIREWALL_GATE
import moe.shizuku.manager.service.AutoStartExtensionSwitch
import moe.shizuku.manager.service.FirewallSwitch
import moe.shizuku.manager.service.ForceDarkSwitch
import moe.shizuku.manager.start.StartStatus
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.isUnderWay
import moe.shizuku.manager.toolbox.autostart.AutoStartGate
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.guardedScope

private val followScope = guardedScope()

/** A start with Loopback changes wireless debugging many times a second, for minutes. */
private const val PLATFORM_SETTLED_MS = 500L

/** Android 17 tells their state to the server only. */
private val PLATFORM_SWITCHES =
    listOf(CoreSwitch.DEVELOPER_OPTIONS, CoreSwitch.USB_DEBUGGING, CoreSwitch.WIRELESS_DEBUGGING)

/**
 * Redraws the widgets of a switch when its state changed, whoever changed it, for as long as this process lives. Heard
 * from where each state is kept, so that nobody who changes one has to think of the widgets.
 */
fun followSwitches(context: Context) {
    val changes =
        switchChanges(
            StartStatusReporter.status,
            ShizukuSettings.getPreferences().changedKeys(),
            CoreSwitch.platformSettingChanges(context),
            ShizukuStateMachine.asFlow().map { it == RUNNING },
            FirewallChain.changes,
        )
    val _ = followScope.launch {
        // Each by itself, so that one that fails does not end the others.
        changes.collect { switch -> followScope.launch { redrawWidgets(context, switch) } }
    }
}

/** The changes that the state machine, which redraws by itself, does not hear of. */
@OptIn(FlowPreview::class)
internal fun switchChanges(
    start: Flow<StartStatus>,
    storedKeys: Flow<String>,
    platform: Flow<Unit>,
    isServerThere: Flow<Boolean>,
    firewallChain: Flow<Unit>,
    platformSettledMs: Long = PLATFORM_SETTLED_MS,
): Flow<LabSwitch> =
    merge(
        // The first is how things are, not a change.
        start.map { it.isUnderWay }.distinctUntilChanged().drop(1).map { CoreSwitch.SERVICE },
        storedKeys.transform { key -> switchesStoredUnder(key).forEach { emit(it) } },
        platform.debounce(platformSettledMs).transform { PLATFORM_SWITCHES.forEach { emit(it) } },
        // Not before the first server: a process that just began has yet to hear of the one that runs.
        isServerThere
            .distinctUntilChanged()
            .dropWhile { !it }
            .transform { (PLATFORM_SWITCHES + FirewallSwitch).forEach { emit(it) } },
        firewallChain.map { FirewallSwitch },
    )

private fun switchesStoredUnder(key: String): List<LabSwitch> =
    when {
        key == ShizukuSettings.Keys.KEY_WATCHDOG -> listOf(CoreSwitch.WATCHDOG)
        HidingLists.isStoredUnder(key) -> listOf(CoreSwitch.HIDING)
        BlockedGates.isStoredUnder(FIREWALL_GATE, key) -> listOf(FirewallSwitch)
        ForceDark.isStoredUnder(key) -> listOf(ForceDarkSwitch)
        AutoStartGate.isStoredUnder(key) -> listOf(AutoStartExtensionSwitch)
        AppManager.isStoredUnder(key) -> listOf(FirewallSwitch, ForceDarkSwitch)
        else -> emptyList()
    }

internal fun SharedPreferences.changedKeys(): Flow<String> = callbackFlow {
    // Held here, as the preferences hold it weakly.
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null) trySend(key).isSuccess
    }
    registerOnSharedPreferenceChangeListener(listener)
    awaitClose { unregisterOnSharedPreferenceChangeListener(listener) }
}

package moe.shizuku.manager.widget

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.shizuku.manager.manage.CoreSwitch
import moe.shizuku.manager.start.StartStatus
import moe.shizuku.manager.start.StartStatusReporter
import moe.shizuku.manager.start.isUnderWay
import moe.shizuku.manager.utils.guardedScope

private val followScope = guardedScope()

/** Redraws the widgets of a switch when its state changed, whoever changed it, for as long as this process lives. */
fun followSwitches(context: Context) {
    val _ = followScope.launch { switchChanges(StartStatusReporter.status).collect { redrawWidgets(context, it) } }
}

/** The changes that the state machine, which redraws by itself, does not hear of. */
internal fun switchChanges(start: Flow<StartStatus>): Flow<CoreSwitch> =
    // The first is how things are, not a change.
    start.map { it.isUnderWay }.distinctUntilChanged().drop(1).map { SERVICE }

package moe.shizuku.manager.ext.store

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.utils.ShizukuStateMachine

/** What changed for an extension outside of its open screen, which reads again what it shows. */
object ExtensionNews {
    private const val WAITING_MAX = 64

    private val changed = MutableSharedFlow<ExtensionId>(0, WAITING_MAX, BufferOverflow.DROP_OLDEST)

    fun tell(id: ExtensionId) {
        val _ = changed.tryEmit(id)
    }

    fun of(id: ExtensionId): Flow<Unit> =
        merge(changed.filter { it == id }, ShizukuStateMachine.asFlow().distinctUntilChanged().drop(1)).map {}
}

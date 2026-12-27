package moe.shizuku.manager.manage

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Android tells no app that another was suspended, so lists of apps hear of kirizuku's own changes here. */
object AppStateChanges {
    private val changes = MutableStateFlow(0)
    val count: StateFlow<Int> = changes.asStateFlow()

    fun happened() = changes.update { it + 1 }
}

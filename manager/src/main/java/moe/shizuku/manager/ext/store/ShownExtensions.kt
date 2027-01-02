package moe.shizuku.manager.ext.store

import java.util.concurrent.ConcurrentHashMap
import moe.shizuku.manager.ext.manifest.ExtensionId

/** The extensions whose page is open. One can be open twice, as its next page starts before the last one stops. */
internal object ShownExtensions {
    private val pages = ConcurrentHashMap<ExtensionId, Int>()

    fun opened(id: ExtensionId) {
        val _ = pages.merge(id, 1, Int::plus)
    }

    fun closed(id: ExtensionId) {
        val _ = pages.computeIfPresent(id) { _, count -> (count - 1).takeIf { it > 0 } }
    }

    operator fun contains(id: ExtensionId): Boolean = pages.containsKey(id)
}

package moe.shizuku.manager.utils

/**
 * Jobs that only their owner can see, at most [countMax] of them. One that is over stays to be read until its place is
 * needed.
 */
class OwnedJobs<J>(private val countMax: Int, private val isOver: (J) -> Boolean) {
    private class Entry<J>(val owner: String, val job: J)

    private val entries = LinkedHashMap<Int, Entry<J>>()
    private var lastId = 0

    /** Its id, or null when [countMax] run already. */
    @Synchronized
    fun add(owner: String, job: J): Int? {
        if (entries.size >= countMax) {
            val oldestOver = entries.entries.firstOrNull { isOver(it.value.job) } ?: return null
            entries.remove(oldestOver.key)
        }
        lastId += 1
        entries[lastId] = Entry(owner, job)
        return lastId
    }

    @Synchronized fun find(owner: String, id: Int): J? = entries[id]?.takeIf { it.owner == owner }?.job
}

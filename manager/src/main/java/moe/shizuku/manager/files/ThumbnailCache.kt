package moe.shizuku.manager.files

import java.util.LinkedHashMap

/**
 * In-memory bounded LRU thumbnail cache enforcing `THUMB_CACHE_BYTES_MAX = 16 MiB`
 * and `THUMB_PX_MAX = 192`.
 */
class ThumbnailCache(
    private val maxBytes: Int = THUMB_CACHE_BYTES_MAX,
) {
    private val entries = LinkedHashMap<String, ByteArray>(64, 0.75f, true)
    private var currentBytes = 0

    @Synchronized
    fun get(key: String): ByteArray? = entries[key]

    @Synchronized
    fun put(key: String, bytes: ByteArray) {
        if (bytes.size > maxBytes) return
        entries.remove(key)?.let { prev -> currentBytes -= prev.size }
        entries[key] = bytes
        currentBytes += bytes.size
        evictIfNeeded()
    }

    @Synchronized
    fun totalBytes(): Int = currentBytes

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
        currentBytes = 0
    }

    private fun evictIfNeeded() {
        val it = entries.entries.iterator()
        while (currentBytes > maxBytes && it.hasNext()) {
            val evicted = it.next()
            currentBytes -= evicted.value.size
            it.remove()
        }
    }

    companion object {
        const val THUMB_CACHE_BYTES_MAX = 16 * 1024 * 1024
        const val THUMB_PX_MAX = 192
        const val THUMB_CONCURRENCY_MAX = 4

        fun computeInSampleSize(width: Int, height: Int, maxPx: Int = THUMB_PX_MAX): Int {
            if (width <= maxPx && height <= maxPx) return 1
            var sample = 1
            while (width / (sample * 2) >= maxPx || height / (sample * 2) >= maxPx) {
                sample *= 2
            }
            return sample
        }
    }
}

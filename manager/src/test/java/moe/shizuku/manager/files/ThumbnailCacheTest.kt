package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailCacheTest {
    @Test
    fun evictsLeastRecentlyUsedEntriesToStayWithinByteCap() {
        val cache = ThumbnailCache(maxBytes = 100)
        cache.put("a", ByteArray(40))
        cache.put("b", ByteArray(40))
        assertNotNull(cache.get("a")) // touch "a" so "b" is LRU
        cache.put("c", ByteArray(40))

        assertTrue(cache.totalBytes() <= 100)
        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertNotNull(cache.get("c"))
    }

    @Test
    fun computeInSampleSizeDownsamplesLargeDimensions() {
        assertEquals(1, ThumbnailCache.computeInSampleSize(128, 128, maxPx = 192))
        assertEquals(4, ThumbnailCache.computeInSampleSize(800, 600, maxPx = 192))
        assertEquals(16, ThumbnailCache.computeInSampleSize(4000, 3000, maxPx = 192))
    }
}

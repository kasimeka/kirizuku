package moe.shizuku.manager.toolbox.mergesplits

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitMergerTest {
    private val arm64Device =
        DeviceProfile(
            abis = listOf("arm64_v8a", "armeabi_v7a"),
            densityBucket = "xxhdpi",
            languages = setOf("en", "ar"),
        )

    @Test
    fun `matches abi splits against device abis`() {
        assertTrue(SplitMerger.matchesDevice("split_config.arm64_v8a.apk", arm64Device))
        assertTrue(SplitMerger.matchesDevice("config.armeabi_v7a.apk", arm64Device))
        assertFalse(SplitMerger.matchesDevice("split_config.x86_64.apk", arm64Device))
    }

    @Test
    fun `matches density and nodpi splits`() {
        assertTrue(SplitMerger.matchesDevice("split_config.xxhdpi.apk", arm64Device))
        assertTrue(SplitMerger.matchesDevice("split_config.nodpi.apk", arm64Device))
        assertFalse(SplitMerger.matchesDevice("split_config.mdpi.apk", arm64Device))
    }

    @Test
    fun `matches language splits by primary language`() {
        assertTrue(SplitMerger.matchesDevice("split_config.en.apk", arm64Device))
        assertTrue(SplitMerger.matchesDevice("split_config.ar_rEG.apk", arm64Device))
        assertFalse(SplitMerger.matchesDevice("split_config.fr.apk", arm64Device))
    }

    @Test
    fun `keeps base and feature splits regardless of config`() {
        assertTrue(SplitMerger.matchesDevice("base.apk", arm64Device))
        assertTrue(SplitMerger.matchesDevice("split_dynamic_feature.apk", arm64Device))
    }

    @Test
    fun `defaultSelection respects mode`() {
        val splits =
            listOf(
                SplitEntry("base.apk", 100L, isBase = true, matchesDevice = true),
                SplitEntry("split_config.arm64_v8a.apk", 50L, isBase = false, matchesDevice = true),
                SplitEntry("split_config.x86_64.apk", 50L, isBase = false, matchesDevice = false),
            )
        assertEquals(
            setOf("base.apk", "split_config.arm64_v8a.apk"),
            SplitMerger.defaultSelection(splits, MergeMode.DeviceOnly),
        )
        assertEquals(
            setOf("base.apk", "split_config.arm64_v8a.apk", "split_config.x86_64.apk"),
            SplitMerger.defaultSelection(splits, MergeMode.Universal),
        )
    }

    @Test
    fun `recognizes split archive extensions`() {
        assertTrue(SplitMerger.isSplitArchive("app.apks"))
        assertTrue(SplitMerger.isSplitArchive("APP.APKM"))
        assertTrue(SplitMerger.isSplitArchive("game.xapk"))
        assertFalse(SplitMerger.isSplitArchive("app.apk"))
    }

    @Test
    fun `inspectSplits picks only highest-priority abi when multiple match`() {
        val archive = File.createTempFile("split-test-", ".apks")
        try {
            ZipOutputStream(archive.outputStream()).use { zip ->
                listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.armeabi_v7a.apk").forEach { name ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(byteArrayOf(1))
                    zip.closeEntry()
                }
            }
            val splits = SplitMerger.inspectSplits(archive, arm64Device)
            assertEquals(
                setOf("base.apk", "split_config.arm64_v8a.apk"),
                SplitMerger.defaultSelection(splits, MergeMode.DeviceOnly),
            )
        } finally {
            archive.delete()
        }
    }

    @Test
    fun `inspectSplits falls back to secondary abi when primary is absent`() {
        val archive = File.createTempFile("split-test-", ".apks")
        try {
            ZipOutputStream(archive.outputStream()).use { zip ->
                listOf("base.apk", "split_config.armeabi_v7a.apk").forEach { name ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(byteArrayOf(1))
                    zip.closeEntry()
                }
            }
            val splits = SplitMerger.inspectSplits(archive, arm64Device)
            assertEquals(
                setOf("base.apk", "split_config.armeabi_v7a.apk"),
                SplitMerger.defaultSelection(splits, MergeMode.DeviceOnly),
            )
        } finally {
            archive.delete()
        }
    }
}

package moe.shizuku.manager.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConflictPlanTest {
    @Test
    fun classifyAndCanMergeCoverAllFourCombinations() {
        assertEquals(
            ConflictPlan.ConflictKind.FILE_ON_FILE,
            ConflictPlan.classify(sourceIsDir = false, destIsDir = false),
        )
        assertEquals(ConflictPlan.ConflictKind.DIR_ON_DIR, ConflictPlan.classify(sourceIsDir = true, destIsDir = true))
        assertEquals(
            ConflictPlan.ConflictKind.FILE_ON_DIR,
            ConflictPlan.classify(sourceIsDir = false, destIsDir = true),
        )
        assertEquals(
            ConflictPlan.ConflictKind.DIR_ON_FILE,
            ConflictPlan.classify(sourceIsDir = true, destIsDir = false),
        )

        assertTrue(ConflictPlan.ConflictKind.DIR_ON_DIR.canMerge)
        assertFalse(ConflictPlan.ConflictKind.FILE_ON_FILE.canMerge)
        assertFalse(ConflictPlan.ConflictKind.FILE_ON_DIR.canMerge)
        assertFalse(ConflictPlan.ConflictKind.DIR_ON_FILE.canMerge)
    }

    @Test
    fun effectiveActionDowngradesMergeOnNonDirectoryConflicts() {
        val merge = ConflictPlan.Decision(ConflictPlan.Action.MERGE, ConflictPlan.Scope.APPLY_ALL)
        assertEquals(
            ConflictPlan.Action.MERGE,
            ConflictPlan.effectiveAction(merge, ConflictPlan.ConflictKind.DIR_ON_DIR),
        )
        assertEquals(
            ConflictPlan.Action.KEEP_BOTH,
            ConflictPlan.effectiveAction(merge, ConflictPlan.ConflictKind.FILE_ON_FILE),
        )
    }

    @Test
    fun keepBothNamePreservesExtensionAndCompoundTarGz() {
        val existing = setOf("notes.txt", "notes (1).txt", "backup.tar.gz")
        assertEquals("notes (2).txt", ConflictPlan.keepBothName("notes.txt") { it in existing })
        assertEquals("backup (1).tar.gz", ConflictPlan.keepBothName("backup.tar.gz") { it in existing })
        assertEquals("Makefile (1)", ConflictPlan.keepBothName("Makefile") { it == "Makefile" })
    }

    @Test
    fun actionAndScopeParseClosedWireValues() {
        assertEquals(ConflictPlan.Action.REPLACE, ConflictPlan.Action.fromWire("replace"))
        assertNull(ConflictPlan.Action.fromWire("overwrite_all"))
        assertEquals(ConflictPlan.Scope.APPLY_ALL, ConflictPlan.Scope.fromWire("apply_all"))
        assertEquals(ConflictPlan.Scope.THIS_ITEM, ConflictPlan.Scope.fromWire("other"))
    }

    @Test
    fun placementTellsWhatACopyWouldDestroy() {
        assertEquals(ConflictPlan.Placement.SAME, ConflictPlan.placementOf("/a/b", "/a/b"))
        assertEquals(ConflictPlan.Placement.INSIDE_SOURCE, ConflictPlan.placementOf("/a/b", "/a/b/c/b"))
        assertEquals(ConflictPlan.Placement.HOLDS_SOURCE, ConflictPlan.placementOf("/a/b/b", "/a/b"))
        assertEquals(ConflictPlan.Placement.SEPARATE, ConflictPlan.placementOf("/a/b", "/a/bc"))
    }
}

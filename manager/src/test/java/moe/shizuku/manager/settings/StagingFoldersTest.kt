package moe.shizuku.manager.settings

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StagingFoldersTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a backup that is handed over does not touch one that the user still looks at`() {
        val folders = StagingFolders(File(folder.root, "restoring"))
        assertNotEquals(folders.next(), folders.next())
    }

    @Test
    fun `what a process that died has left is deleted`() {
        val left = folder.newFolder("restoring", "1")
        val _ = StagingFolders(File(folder.root, "restoring"))
        assertFalse(left.exists())
    }
}

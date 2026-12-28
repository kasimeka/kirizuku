package moe.shizuku.manager.settings

import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** A folder in [root] for each backup that is read, so that none unpacks over one that still waits to be restored. */
internal class StagingFolders(private val root: File) {
    private val given = AtomicInteger()

    init {
        // What a process that died has left.
        root.deleteRecursively()
    }

    fun next(): File = File(root, given.incrementAndGet().toString())
}

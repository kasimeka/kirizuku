package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A shell that refuses stands for root that cannot act as the shell user: what was still done in the shell's folder was
 * done as root. The service's search is left out, as a pipe takes Android.
 */
class PrivilegedFilesServiceTest {
    private class Refused : RuntimeException()

    private val refusing =
        PrivilegedFilesService(
            object : ShellIdentity {
                override fun <T> act(work: () -> T): T = throw Refused()
            },
            ownPackage = "moe.shizuku.privileged.api",
            documentsOf = { error("no other user") },
        )

    @Test
    fun `another user's files are that user's provider's, and no other's`() {
        val asked = mutableListOf<Int>()
        val service =
            PrivilegedFilesService(
                object : ShellIdentity {
                    override fun <T> act(work: () -> T): T = throw Refused()
                },
                ownPackage = "moe.shizuku.privileged.api",
                documentsOf = {
                    asked += it.value
                    error("asked")
                },
            )
        val path = "/storage/emulated/11/a"
        val calls: List<() -> Any?> =
            listOf(
                { service.open(path, ParcelFileDescriptor.MODE_READ_ONLY) },
                { service.listRich(path, 1) },
                { service.statRich(path) },
                { service.createFile(path) },
                { service.mkdir(path) },
                { service.delete(path, true) },
                { service.rename(path, "$path-2") },
            )
        for (call in calls) assertTrue(runCatching(call).isFailure)
        assertEquals(calls.map { 11 }, asked)
        assertFalse(service.rename(path, "/sdcard/a"))
        assertFalse(service.rename("/sdcard/a", path))
        assertTrue(runCatching { service.chmod(path, 0) }.isFailure)
        assertEquals(calls.size, asked.size)
    }

    private val operations: Map<String, (String) -> Unit> =
        mapOf(
            "open" to { path -> refusing.open(path, ParcelFileDescriptor.MODE_WRITE_ONLY).close() },
            "list" to { path -> refusing.list(path).close() },
            "listRich" to { path -> refusing.listRich(path, 1).close() },
            "statRich" to
                { path ->
                    val _ = refusing.statRich(path)
                },
            "createFile" to
                { path ->
                    val _ = refusing.createFile(path)
                },
            "chmod" to
                { path ->
                    val _ = refusing.chmod(path, 0)
                },
            "chown" to
                { path ->
                    val _ = refusing.chown(path, 0, 0)
                },
            "exists" to
                { path ->
                    val _ = refusing.exists(path)
                },
            "mkdir" to
                { path ->
                    val _ = refusing.mkdir(path)
                },
            "rename from" to
                { path ->
                    val _ = refusing.rename(path, "$path-2")
                },
            "rename to" to
                { path ->
                    val _ = refusing.rename("$path-2", path)
                },
            "delete" to
                { path ->
                    val _ = refusing.delete(path, true)
                },
        )

    private fun refusedAt(path: String): Set<String> =
        operations.filterValues { runCatching { it(path) }.exceptionOrNull() is Refused }.keys

    @Test
    fun `nothing is done as root in the folder of the shell`() {
        assertEquals(operations.keys, refusedAt("/data/local/tmp/install-1/kirizuku.json"))
    }

    @Test
    fun `what nobody can move by itself is copied`() {
        val (shells, other) = "/data/local/tmp/a" to "/data/data/a.b/a"
        assertEquals(listOf(false, false), listOf(refusing.rename(shells, other), refusing.rename(other, shells)))
    }

    @Test
    fun `root does elsewhere what it was asked to`() {
        val folder = createTempDirectory("files").toFile()
        try {
            assertEquals(emptySet<String>(), refusedAt(folder.resolve("a").path))
        } finally {
            val _ = folder.deleteRecursively()
        }
    }

    @Test
    fun `a path that only passes the folder of the shell is led by it too`() {
        val led =
            listOf("/data/local/tmp", "/data/local/tmp/", "//data/./local//tmp/a", "/data/adb/../local/tmp/a") +
                listOf("/data/local/tmp/link/../../adb/kirizuku.json", "/data/local/tmp/../../adb") +
                listOf("/data/user_de/0/com.android.shell/a", "/data/user/0/com.android.shell/a") +
                listOf("/data/data/com.android.shell/a", "/data/local/tests/a") +
                listOf("/data_mirror/data_de/null/0/com.android.shell/a")
        for (path in led) assertTrue(path, leadsThroughShellFolder(path))
        for (path in listOf("/", "/data/adb/tmp", "/data/local", "/data/local/tmpfile", "/sdcard/data/local/tmp")) {
            assertFalse(path, leadsThroughShellFolder(path))
        }
    }
}

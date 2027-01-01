package moe.shizuku.manager.files

import android.os.ParcelFileDescriptor
import java.io.IOException
import moe.shizuku.manager.users.UserId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OtherUserFilesTest {
    /** Names as Android's provider does: a taken one gets a number. What it holds is by document id. */
    private class Documents(vararg files: String) : UserDocuments {
        val held = files.toMutableSet().apply { add("primary:") }

        private fun isFolder(id: String) = id == "primary:" || id.endsWith("dir")

        private fun idIn(folder: String, name: String): String {
            val id = if (folder.endsWith(":")) "$folder$name" else "$folder/$name"
            return generateSequence(1) { it + 1 }.map { "$id ($it)" }.takeIf { id in held }?.first { it !in held } ?: id
        }

        private fun folderOf(id: String) = if ('/' in id) id.substringBeforeLast('/') else id.substringBefore(':') + ":"

        override fun find(id: String): UserDocument? =
            if (id in held) UserDocument(id.substringAfter(':').substringAfterLast('/'), isFolder(id), 1, 2) else null

        override fun inside(id: String): List<UserDocument> =
            held.filter { it != id && folderOf(it) == id }.mapNotNull(::find)

        override fun make(folder: String, name: String, isFolder: Boolean): String =
            idIn(folder, name).also { held += it }

        override fun rename(id: String, folder: String, name: String): String {
            held -= id
            return idIn(folder, name).also { held += it }
        }

        override fun delete(id: String, recursive: Boolean) {
            if (!recursive && inside(id).isNotEmpty()) throw IOException("not empty")
            held.removeAll { it == id || it.startsWith("$id/") }
        }

        override fun open(id: String, mode: String): ParcelFileDescriptor = throw IOException("none in a test")
    }

    private fun path(inside: String) = requireNotNull(UserStoragePath.of("/storage/emulated/11/$inside"))

    @Test
    fun `only the storage of another user is one`() {
        val self = UserId(0)
        val other =
            listOf(
                    "/storage/emulated/11",
                    "/storage/emulated/11/a/b",
                    "/sdcard/../storage/emulated/11/a",
                    "/storage/emulated/11/a\nb",
                )
                .map {
                    UserStoragePath.ofOther(it, self)?.documentId
                }
        assertEquals(listOf("primary:", "primary:a/b", "primary:a", "primary:a\nb"), other)
        for (own in
            listOf("/storage/emulated/0/a", "/storage/emulated", "/storage/emulated/11a", "/storage/AB-12/11")) {
            assertNull(own, UserStoragePath.ofOther(own, self))
        }
    }

    @Test
    fun `a file that is renamed over another takes its place`() {
        val documents = Documents("primary:new", "primary:old")
        assertTrue(OtherUserFiles { documents }.rename(path("new"), path("old")))
        assertEquals(setOf("primary:", "primary:old"), documents.held)
    }

    @Test
    fun `a file that cannot take the place of another leaves it there`() {
        val documents = Documents("primary:dir", "primary:dir/a", "primary:a")
        val failing =
            object : UserDocuments by documents {
                override fun rename(id: String, folder: String, name: String) =
                    if (id == "primary:dir/a") throw IOException("refused") else documents.rename(id, folder, name)
            }
        assertThrows(IOException::class.java) { OtherUserFiles { failing }.rename(path("dir/a"), path("a")) }
        assertEquals(setOf("primary:", "primary:dir", "primary:dir/a", "primary:a"), documents.held)
    }

    @Test
    fun `what needs a copy is not renamed`() {
        val files = OtherUserFiles { Documents("primary:a", "primary:dir") }
        assertFalse(files.rename(path("dir"), path("bdir/dir")))
        assertFalse(files.rename(path("a"), path("a").copy(user = UserId(12))))
        assertFalse(files.rename(path("a"), path("dir")))
    }

    @Test
    fun `a name whose letters only change case is not lost between its two steps`() {
        val documents = Documents("primary:a")
        assertTrue(OtherUserFiles { documents }.rename(path("a"), path("A")))
        assertEquals(setOf("primary:", "primary:A"), documents.held)
        val failing =
            object : UserDocuments by documents {
                override fun rename(id: String, folder: String, name: String) =
                    if (name == "a") throw IOException("refused") else documents.rename(id, folder, name)
            }
        assertThrows(IOException::class.java) { OtherUserFiles { failing }.rename(path("A"), path("a")) }
        assertEquals(setOf("primary:", "primary:A"), documents.held)
    }

    @Test
    fun `a name that Android would change is refused`() {
        assertEquals(
            listOf(true, true, true, false),
            listOf(".a", ".dir/a", "12:30", "dir/a.b").map { path(it).isRefused },
        )
        val documents = Documents("primary:a")
        val files = OtherUserFiles { documents }
        assertThrows(IOException::class.java) { files.makeFile(path(".dir/b")) }
        assertThrows(IOException::class.java) { files.rename(path("a"), path(".a")) }
        assertEquals(setOf("primary:", "primary:a"), documents.held)
    }

    @Test
    fun `a name that is taken is not made under another`() {
        val documents = Documents("primary:a")
        assertThrows(IOException::class.java) { OtherUserFiles { documents }.makeFile(path("a")) }
        assertEquals(setOf("primary:", "primary:a"), documents.held)
    }

    @Test
    fun `missing folders are made on the way`() {
        val documents = Documents()
        OtherUserFiles { documents }.makeFolder(path("adir/bdir"))
        assertEquals(setOf("primary:", "primary:adir", "primary:adir/bdir"), documents.held)
    }

    @Test
    fun `a folder with files in it only goes with them`() {
        val documents = Documents("primary:dir", "primary:dir/a")
        val files = OtherUserFiles { documents }
        assertFalse(files.delete(path("dir"), recursive = false))
        assertTrue(files.delete(path("dir"), recursive = true))
        assertFalse(files.delete(path(""), recursive = true))
        assertEquals(setOf("primary:"), documents.held)
    }

    @Test
    fun `what the provider hides is not deleted as if it were not there`() {
        val documents = Documents("primary:Android")
        val folders =
            object : UserDocuments by documents {
                override fun find(id: String) = documents.find(id)?.copy(isFolder = true)
            }
        val files = OtherUserFiles { folders }
        assertEquals(listOf("data", "obb"), files.list(path("Android")).map { it.name })
        assertFalse(files.delete(path("Android"), recursive = false))
        for (closed in listOf("Android/data", "android/Data/a.b")) {
            assertThrows(closed, IOException::class.java) { files.list(path(closed)) }
        }
    }

    @Test
    fun `a search walks the folders of the other user`() {
        val documents = Documents("primary:dir", "primary:dir/note", "primary:note")
        val found = mutableListOf<String>()
        val root = "/storage/emulated/11"
        val end =
            TreeSearch.run(
                FileQuery(root, "note", showHidden = false),
                OtherUserTree(OtherUserFiles { documents }),
                isWanted = { true },
                isOffLimits = { false },
            ) { folder, name ->
                found += "$folder/$name"
            }
        assertEquals(TreeSearch.End.WHOLE_TREE, end)
        assertEquals(listOf("$root/note", "$root/dir/note"), found)
    }
}

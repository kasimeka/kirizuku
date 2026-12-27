package moe.shizuku.manager.ext.extensions

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ext.api.FileHandover
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.api.filesApi
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreFunctions
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.files.FileJobRunner
import moe.shizuku.manager.files.FileSearches
import moe.shizuku.manager.files.FilesBackend
import moe.shizuku.manager.files.TempFileStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** An extension that somebody else could have written, with the app's own files API on a folder of this machine. */
class SampleExtensionTest {
    @get:Rule val folder = TemporaryFolder()

    private val source =
        listOf(File("../../kirizuku-extensions-api"), File("../.gradle/git-deps/kirizuku-extensions-api"))
            .map { File(it, "samples/folder_notes") }
            .first { it.isDirectory }
    private val asked = CopyOnWriteArrayList<String>()
    private val toasts = CopyOnWriteArrayList<String>()

    private val core = CoreFunctions { _, method, args ->
        if (method == "toast") toasts += args.asMapOrNull()?.get("message").asStrOrNull().orEmpty()
        LuaValue.Nil
    }

    private object NoOtherApps : FileHandover {
        override fun access() = FilesBackend.Mode.entries.first()

        override fun openWith(path: String, name: String, mimeType: String?, chooser: Boolean) = false

        override fun share(paths: List<String>) = Unit

        override fun open(uri: String) = error("nothing was handed over")

        override fun hasInstaller() = false
    }

    private fun session(grantFor: (String) -> ExtensionGrant): ExtensionSession {
        val files = TempFileStore()
        val prefs =
            apiNamespace("prefs") {
                on("get") { folder.root.path.lua() }
                on("set") { LuaValue.Nil }
            }
        return ExtensionSession(
            manifest = (ManifestLoader.load(File(source, "manifest.lua").readText()) as ManifestResult.Ok).manifest,
            preludeSource = ExtensionTestHarness.prelude,
            entrySource = File(source, "init.lua").readText(),
            moduleLoader = { null },
            capabilities =
                CapabilityRegistry(
                    core,
                    listOf(filesApi(files, FileJobRunner(files), FileSearches(files), NoOtherApps), prefs),
                ),
            permissionHandler = {
                asked += it.capability.id
                grantFor(it.capability.id)
            },
        )
    }

    private fun ExtensionSession.awaitScreen(shows: (String) -> Boolean) = runBlocking {
        withTimeoutOrNull(SCREEN_MS_MAX) {
                state.first { it is UiScreenState.Failed || it is UiScreenState.Ready && shows(it.screen.toString()) }
            }
            .let { check(it is UiScreenState.Ready) { "${it ?: state.value}" } }
    }

    private fun awaitToast(expected: String) {
        val deadline = System.nanoTime() + SCREEN_MS_MAX * 1_000_000
        while (expected !in toasts) {
            check(System.nanoTime() < deadline) { "only $toasts was said" }
            Thread.onSpinWait()
        }
    }

    private fun ExtensionSession.openFirstNote() {
        start()
        awaitScreen { "a.txt" in it && "back_up" in it }
        dispatchClick("open:1")
        awaitScreen { "alpha" in it }
    }

    @Test
    fun `a note is read, changed and written`() {
        val note = File(folder.root, "a.txt").apply { writeText("alpha") }
        session { ExtensionGrant.Once }
            .use { session ->
                session.openFirstNote()
                assertEquals(setOf("files.read"), asked.toSet())
                session.dispatchChange("text", LuaValue.of("changed"))
                session.dispatchClick("save")
                session.awaitScreen { "back_up" in it }
            }
        assertEquals("changed", note.readText())
        assertEquals(setOf("files.read", "files.write"), asked.toSet())
    }

    @Test
    fun `without the permission nothing is written`() {
        val note = File(folder.root, "a.txt").apply { writeText("alpha") }
        session { if (it == "files.write") ExtensionGrant.Denied else ExtensionGrant.Once }
            .use { session ->
                session.openFirstNote()
                session.dispatchChange("text", LuaValue.of("changed"))
                session.dispatchClick("save")
                awaitToast("permission denied: Write files")
            }
        assertEquals("alpha", note.readText())
    }

    @Test
    fun `without the permission nothing is read`() {
        File(folder.root, "a.txt").writeText("alpha")
        session { ExtensionGrant.Denied }
            .use { session ->
                session.start()
                session.awaitScreen { "permission denied: Read files" in it }
            }
        assertEquals(listOf("files.read"), asked)
    }

    @Test
    fun `the backup is an archive of the notes, not of a folder called like one`() {
        File(folder.root, "a.txt").writeText("alpha")
        File(folder.root, "folder.txt").mkdir()
        val backup = File(folder.root, "notes.zip")
        session { ExtensionGrant.Once }
            .use { session ->
                session.start()
                session.awaitScreen { "back_up" in it }
                session.dispatchClick("back_up")
                awaitToast("Backup done")
            }
        ZipFile(backup).use { zip ->
            assertEquals(listOf("a.txt"), zip.entries().toList().map { it.name })
            assertEquals("alpha", zip.getInputStream(zip.getEntry("a.txt")).reader().readText())
        }
    }

    private companion object {
        const val SCREEN_MS_MAX = 10_000L
    }
}

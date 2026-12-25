package moe.shizuku.manager.toolbox.install

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallerSessionTest {

    @Test
    fun `a session starts from the saved options with replace on until anything is saved`() {
        val store = MemoryOptionsStore()
        val session = InstallerSession(store)

        assertTrue(session.options.replace)
        assertFalse(session.options.grantAll)
        assertEquals(InstallUser.Current, session.options.user)
        assertEquals(InstallLocation.Auto, session.options.location)
        assertNull(session.options.dexoptFilter)
        assertNull(session.options.installerPackage)
        assertNull(session.options.referrer)
    }

    @Test
    fun `changing an option writes it immediately`() {
        val store = MemoryOptionsStore()
        val session = InstallerSession(store)

        session.changeOptions(session.options.copy(replace = false, grantAll = true, user = InstallUser.All))

        assertFalse(store.saved.replace)
        assertTrue(store.saved.grantAll)
        assertEquals(InstallUser.All, store.saved.user)
        assertFalse(session.options.replace)
        assertTrue(session.options.grantAll)
    }

    @Test
    fun `the next session restores the saved switches, user, location, dexopt, and spoofed source`() {
        val store = MemoryOptionsStore()
        val first = InstallerSession(store)
        first.changeOptions(
            first.options.copy(
                replace = false,
                grantAll = true,
                allowTest = true,
                keepRunning = true,
                skipVerification = true,
                bypassLowTargetSdk = true,
                instant = true,
                rollback = true,
                ignoreDexoptProfile = true,
                user = InstallUser.All,
                location = InstallLocation.Shared,
                dexoptFilter = "speed",
                installerPackage = "com.android.vending",
            )
        )

        val next = InstallerSession(store)

        assertFalse(next.options.replace)
        assertTrue(next.options.grantAll)
        assertTrue(next.options.allowTest)
        assertTrue(next.options.keepRunning)
        assertTrue(next.options.skipVerification)
        assertTrue(next.options.bypassLowTargetSdk)
        assertTrue(next.options.instant)
        assertTrue(next.options.rollback)
        assertTrue(next.options.ignoreDexoptProfile)
        assertEquals(InstallUser.All, next.options.user)
        assertEquals(InstallLocation.Shared, next.options.location)
        assertEquals("speed", next.options.dexoptFilter)
        assertEquals("com.android.vending", next.options.installerPackage)
    }

    @Test
    fun `the referrer is used for this visit and is empty on the next session`() {
        val store = MemoryOptionsStore()
        val first = InstallerSession(store)
        first.changeOptions(first.options.copy(referrer = "https://example.test/from"))

        assertEquals("https://example.test/from", first.options.referrer)
        assertNull(store.saved.referrer)

        val next = InstallerSession(store)
        assertNull(next.options.referrer)
    }

    @Test
    fun `a completed pick replaces the packages already chosen`() {
        val session = InstallerSession(MemoryOptionsStore(), RecordingInstaller())
        session.replace(listOf(pkg("a.apk"), pkg("b.apk")))

        session.replace(listOf(pkg("c.apk")))

        assertEquals(listOf("c.apk"), session.packages.map { it.name })
    }

    @Test
    fun `add appends packages to the set already chosen`() {
        val session = InstallerSession(MemoryOptionsStore(), RecordingInstaller())
        session.replace(listOf(pkg("a.apk")))

        session.append(listOf(pkg("b.apk"), pkg("c.apk")))

        assertEquals(listOf("a.apk", "b.apk", "c.apk"), session.packages.map { it.name })
    }

    @Test
    fun `removing a package drops it, and removing the last returns an empty set`() {
        val session = InstallerSession(MemoryOptionsStore(), RecordingInstaller())
        session.replace(listOf(pkg("a.apk"), pkg("b.apk")))

        session.remove("a.apk")
        assertEquals(listOf("b.apk"), session.packages.map { it.name })

        session.remove("b.apk")
        assertTrue(session.packages.isEmpty())
    }

    @Test
    fun `a batch installs in the order chosen and continues after a failure`() = runBlocking {
        val installer = RecordingInstaller(failOn = setOf("bad.apk"))
        val session = InstallerSession(MemoryOptionsStore(), installer)
        session.replace(listOf(pkg("bad.apk"), pkg("good.apk")))

        session.install()

        assertEquals(listOf("bad.apk", "good.apk"), installer.installed)
        assertEquals(2, session.results.size)
        assertTrue(session.results[0].outcome is AppInstall.Outcome.Failed)
        assertTrue(session.results[1].outcome is AppInstall.Outcome.Done)
    }

    @Test
    fun `cancel stops the batch before the next package and leaves the started install to finish`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val installer =
            RecordingInstaller(
                before = { path ->
                    if (path.endsWith("first.apk")) {
                        started.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                }
            )
        val session = InstallerSession(MemoryOptionsStore(), installer)
        session.replace(listOf(pkg("first.apk"), pkg("second.apk")))

        val run = Thread { runBlocking { session.install() } }
        run.start()
        check(started.await(5, TimeUnit.SECONDS))
        session.cancel()
        release.countDown()
        run.join(5_000)

        assertEquals(listOf("first.apk"), installer.installed)
        assertEquals(listOf("first.apk"), session.results.map { it.name })
        assertEquals(listOf("first.apk", "second.apk"), session.packages.map { it.name })
    }

    @Test
    fun `two files with the same package name stay as two installs`() = runBlocking {
        val installer = RecordingInstaller()
        val session = InstallerSession(MemoryOptionsStore(), installer)
        session.replace(
            listOf(
                ChosenPackage(id = "1", path = "/tmp/one.apk", name = "one.apk"),
                ChosenPackage(id = "2", path = "/tmp/two.apk", name = "two.apk"),
            )
        )

        session.install()

        assertEquals(listOf("/tmp/one.apk", "/tmp/two.apk"), installer.paths)
        assertEquals(2, session.results.size)
    }

    @Test
    fun `an unreadable file is named and the files that copied stay in the batch`() {
        val session = InstallerSession(MemoryOptionsStore(), RecordingInstaller())

        session.replace(
            packages = listOf(pkg("kept.apk")),
            unread = listOf("broken.apk"),
        )

        assertEquals(listOf("kept.apk"), session.packages.map { it.name })
        assertEquals(listOf("broken.apk"), session.unread)
    }

    @Test
    fun `the batch uses the options captured when it started`() = runBlocking {
        val installer = RecordingInstaller()
        val session = InstallerSession(MemoryOptionsStore(), installer)
        session.replace(listOf(pkg("a.apk")))
        session.changeOptions(session.options.copy(grantAll = true, referrer = "https://from.test"))

        session.install()
        session.changeOptions(session.options.copy(grantAll = false, referrer = null))

        assertTrue(installer.options.single().grantAll)
        assertEquals("https://from.test", installer.options.single().referrer)
        assertTrue(session.lastOptions!!.grantAll)
        assertEquals("https://from.test", session.lastOptions!!.referrer)
    }
}

private fun pkg(name: String) = ChosenPackage(id = name, path = "/tmp/$name", name = name)

private class RecordingInstaller(
    private val failOn: Set<String> = emptySet(),
    private val before: (String) -> Unit = {},
) : PackageInstall {
    val paths = mutableListOf<String>()
    val installed = mutableListOf<String>()
    val options = mutableListOf<AppInstall.Options>()

    override suspend fun install(
        path: String,
        options: AppInstall.Options,
        onOutput: (String) -> Unit,
    ): AppInstall.Outcome {
        before(path)
        paths += path
        installed += path.substringAfterLast('/')
        this.options += options
        onOutput("ok\n")
        return if (path.substringAfterLast('/') in failOn) {
            AppInstall.Outcome.Failed("refused")
        } else {
            AppInstall.Outcome.Done(emptyList())
        }
    }
}

private class MemoryOptionsStore : InstallerOptionsStore {
    var saved: AppInstall.Options = AppInstall.Options()

    override fun load(): AppInstall.Options = saved

    override fun save(options: AppInstall.Options) {
        saved = options.copy(referrer = null)
    }
}

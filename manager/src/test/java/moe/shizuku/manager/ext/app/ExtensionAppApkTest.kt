package moe.shizuku.manager.ext.app

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlElement
import java.io.File
import java.util.zip.ZipFile
import moe.shizuku.manager.ext.manifest.ExtensionApp
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.FileHandler
import moe.shizuku.manager.ext.manifest.OpenAction
import moe.shizuku.manager.utils.STUB_TARGET_META_DATA
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The APK of an extension's app, written out and read back the way a device reads it. */
class ExtensionAppApkTest {
    private val label = 0x01010001
    private val name = 0x01010003
    private val exported = 0x01010010
    private val value = 0x01010024
    private val mimeType = 0x01010026

    private val handler =
        FileHandler(
            label = "Open as a note",
            actions = setOf(OpenAction.VIEW, OpenAction.SHARE),
            mimeTypes = setOf("text/plain"),
            extensions = setOf("txt"),
        )

    private fun buildOf(id: String, app: ExtensionApp) =
        ExtensionAppBuild(
            host = "moe.example.host",
            extension = checkNotNull(ExtensionId.parse(id)),
            app = app,
            version = "1.2.3",
            noHostMessage = "gone",
            targetSdk = 36,
            minSdk = 30,
        )

    private fun app(launcher: Boolean, opens: List<FileHandler> = listOf(handler)) =
        ExtensionApp(name = "kiri Notes", icon = "filled.folder", launcher = launcher, opens = opens)

    private fun <T> written(build: ExtensionAppBuild, read: (File) -> T): T {
        val stubDex = File(checkNotNull(System.getProperty("kirizuku.stubDex")))
        val out = File.createTempFile("extension", ".apk")
        try {
            extensionAppModule(stubDex.readBytes(), IconLook(byteArrayOf(1), 0x0106002d, 0x01060034), build)
                .writeApk(out)
            return read(out)
        } finally {
            out.delete()
        }
    }

    private fun manifestOf(build: ExtensionAppBuild): AndroidManifestBlock =
        written(build) { ApkModule.loadApkFile(it).androidManifest }

    private fun ResXmlElement.text(id: Int): String? = searchAttributeByResourceId(id)?.valueAsString

    private fun ResXmlElement.children(tag: String): List<ResXmlElement> = getElements(tag).asSequence().toList()

    private fun activityOf(build: ExtensionAppBuild): ResXmlElement =
        manifestOf(build).applicationElement.children("activity").single()

    @Test
    fun `it says which extension of which app it stands for`() {
        val build = buildOf("my-notes", app(launcher = true))
        val manifest = manifestOf(build)
        val metaData = manifest.applicationElement.children("meta-data").associate { it.text(name) to it.text(value) }

        assertEquals("moe.example.host.ext_my_hnotes", manifest.packageName)
        assertEquals("moe.example.host", metaData[STUB_TARGET_META_DATA])
        assertEquals("my-notes", metaData[EXTENSION_META_DATA])
        assertEquals(build.digest, metaData[APP_DIGEST_META_DATA])
        assertEquals("gone", metaData[NO_HOST_META_DATA])
    }

    @Test
    fun `its activity takes what the handler declares, under the handler's label`() {
        val activity = activityOf(buildOf("notes", app(launcher = false)))
        val filter = activity.children("intent-filter").single { it.text(label) != null }

        assertEquals(EXTENSION_ACTIVITY_CLASS, activity.text(name))
        assertEquals(true, activity.searchAttributeByResourceId(exported)?.valueAsBoolean)
        assertEquals("Open as a note", filter.text(label))
        assertEquals(
            setOf("android.intent.action.VIEW", "android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE"),
            filter.children("action").map { it.text(name) }.toSet(),
        )
        assertEquals(listOf("text/plain"), filter.children("data").map { it.text(mimeType) })
    }

    @Test
    fun `this app may see one that has no launcher icon`() {
        val actions =
            activityOf(buildOf("notes", app(launcher = false, opens = emptyList())))
                .children("intent-filter")
                .flatMap { it.children("action") }
                .map { it.text(name) }
        val queries = File("src/main/AndroidManifest.xml").readText().split("<queries>").drop(1)

        assertEquals(listOf(EXTENSION_APP_ACTION), actions)
        assertTrue(queries.any { "\"$EXTENSION_APP_ACTION\"" in it.substringBefore("</queries>") })
    }

    @Test
    fun `only one that asks for it is in the launcher`() {
        fun categories(launcher: Boolean) =
            activityOf(buildOf("notes", app(launcher, opens = emptyList())))
                .children("intent-filter")
                .flatMap { it.children("category") }
                .map { it.text(name) }

        assertEquals(listOf("android.intent.category.LAUNCHER"), categories(launcher = true))
        assertEquals(emptyList<String>(), categories(launcher = false))
    }

    @Test
    fun `its dex has the activity and its icon is there`() {
        written(buildOf("notes", app(launcher = true))) { file ->
            ZipFile(file).use { zip ->
                val dex = zip.getInputStream(zip.getEntry("classes.dex")).readBytes().toString(Charsets.ISO_8859_1)
                assertTrue("L${EXTENSION_ACTIVITY_CLASS.replace('.', '/')};" in dex)
            }
            val module = ApkModule.loadApkFile(file)
            val icon = module.tableBlock.getResource(module.androidManifest.iconResourceId)
            val path = icon.single().resValue.valueAsString
            assertTrue("$path is not in the APK", module.containsFile(path))
        }
    }

    @Test
    fun `another manifest makes another digest`() {
        val build = buildOf("notes", app(launcher = true))

        assertEquals(build.digest, buildOf("notes", app(launcher = true)).digest)
        assertNotEquals(build.digest, buildOf("notes", app(launcher = false)).digest)
    }

    @Test
    fun `ids that look alike get packages of their own`() {
        val packages =
            listOf("a-b", "a_b", "a_hb", "ab").map { extensionPackage("h", checkNotNull(ExtensionId.parse(it))) }

        assertEquals(packages.size, packages.toSet().size)
    }

    @Test
    fun `only what the user chose is in the app, and it is remembered there`() {
        val whole = app(launcher = true)
        assertEquals(ExtensionAppPart.entries.toSet(), whole.parts)
        val digests =
            listOf(whole.parts, setOf(ExtensionAppPart.ICON), setOf(ExtensionAppPart.OPEN_WITH)).map { chosen ->
                val build = buildOf("notes", whole.only(chosen))
                val application = manifestOf(build).applicationElement
                val filters = application.children("activity").single().children("intent-filter")
                val actions = filters.flatMap { it.children("action") }.mapNotNull { it.text(name) }
                assertEquals(ExtensionAppPart.ICON in chosen, "android.intent.action.MAIN" in actions)
                assertEquals(ExtensionAppPart.OPEN_WITH in chosen, "android.intent.action.VIEW" in actions)
                val remembered =
                    application.children("meta-data").single { it.text(name) == APP_PARTS_META_DATA }.text(value)
                assertEquals(chosen, decodeParts(checkNotNull(remembered)))
                build.digest
            }
        assertEquals(digests.size, digests.toSet().size)
    }
}

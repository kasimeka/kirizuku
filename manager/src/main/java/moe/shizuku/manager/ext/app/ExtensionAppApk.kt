package moe.shizuku.manager.ext.app

import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.PackageBlock
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import java.security.MessageDigest
import moe.shizuku.manager.ext.manifest.ExtensionApp
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.FileHandler
import moe.shizuku.manager.ext.manifest.OpenAction
import moe.shizuku.manager.utils.STUB_TARGET_META_DATA

const val EXTENSION_ACTIVITY_CLASS = "moe.shizuku.stub.StubExtensionActivity"
const val EXTENSION_META_DATA = "moe.shizuku.stub.extension"
const val NO_HOST_META_DATA = "moe.shizuku.stub.no_host"

/** What the APK was built from, to tell whether it still says what the extension's manifest does. */
const val APP_DIGEST_META_DATA = "moe.shizuku.stub.app"

/** The [ExtensionAppPart]s it was built with, as [encoded]. */
const val APP_PARTS_META_DATA = "moe.shizuku.stub.parts"

/** Android shows an app without a launcher icon to this one only because this one's `queries` name the action. */
const val EXTENSION_APP_ACTION = "moe.shizuku.stub.action.EXTENSION_APP"

/** Counts the ways in which [extensionAppModule] has built its APK. */
private const val LAYOUT = 3

private const val ATTR_LABEL = 0x01010001
private const val ATTR_NAME = 0x01010003
private const val ATTR_EXPORTED = 0x01010010
private const val ATTR_VALUE = 0x01010024
private const val ATTR_MIME_TYPE = 0x01010026
private const val ATTR_THEME = 0x01010000
private const val ATTR_SRC = 0x01010119
private const val ATTR_TINT = 0x01010121
private const val ATTR_DRAWABLE = 0x01010199

private const val PACKAGE_ID = 0x7f
private const val ICON_XML = "res/icon.xml"
private const val ICON_SHAPE = "res/icon_shape.png"

/** Material 3's baseline tones for Android 11, which has no colours of the user's. */
private const val BACKGROUND_DEFAULT = 0xFFEADDFF.toInt()
private const val SHAPE_DEFAULT = 0xFF4F378B.toInt()

/** [background] and [shape] name the system's colours that follow the wallpaper. */
data class IconLook(val shapePng: ByteArray, val background: Int, val shape: Int)

data class ExtensionAppBuild(
    val host: String,
    val extension: ExtensionId,
    val app: ExtensionApp,
    val version: String,
    val noHostMessage: String,
    val targetSdk: Int,
    val minSdk: Int,
) {
    val packageName: String
        get() = extensionPackage(host, extension)

    val digest: String
        get() =
            MessageDigest.getInstance("SHA-256").digest("$LAYOUT\n$host\n${app.toJson()}".toByteArray()).joinToString(
                ""
            ) {
                "%02x".format(it)
            }
}

/** Distinct for distinct ids: an id has `-` and `_`, of which a package name only allows the latter. */
fun extensionPackage(host: String, extension: ExtensionId): String =
    "$host.ext_" + extension.value.replace("_", "__").replace("-", "_h")

/**
 * The APK that is one extension's app: a label, an icon and a single activity that passes on what it receives.
 *
 * No Android type is in reach, so that a test reads back what a device would.
 */
fun extensionAppModule(dex: ByteArray, look: IconLook, build: ExtensionAppBuild): ApkModule {
    val table = TableBlock()
    val manifest = AndroidManifestBlock()
    val module =
        ApkModule().apply {
            setTableBlock(table)
            setManifest(manifest)
            add(ByteInputSource(dex, "classes.dex"))
            add(ByteInputSource(look.shapePng, ICON_SHAPE))
        }
    val resources = table.newPackage(PACKAGE_ID, build.packageName)
    val icon = resources.addIcon(module, look)

    manifest.apply {
        setPackageName(build.packageName)
        setVersionCode(1)
        setVersionName(build.version)
        setApplicationLabel(build.app.name)
        setIconResourceId(icon)
        setTargetSdkVersion(build.targetSdk)
        setMinSdkVersion(build.minSdk)
    }
    val application = manifest.getOrCreateApplicationElement()
    mapOf(
            STUB_TARGET_META_DATA to build.host,
            EXTENSION_META_DATA to build.extension.value,
            NO_HOST_META_DATA to build.noHostMessage,
            APP_DIGEST_META_DATA to build.digest,
            APP_PARTS_META_DATA to build.app.parts.encoded(),
        )
        .forEach { (name, value) ->
            application.newElement("meta-data").apply {
                text("name", ATTR_NAME, name)
                text("value", ATTR_VALUE, value)
            }
        }
    application.newElement("activity").apply {
        text("name", ATTR_NAME, EXTENSION_ACTIVITY_CLASS)
        getOrCreateAndroidAttribute("exported", ATTR_EXPORTED).setValueAsBoolean(true)
        reference("theme", ATTR_THEME, android.R.style.Theme_Translucent_NoTitleBar)
        newElement("intent-filter").newElement("action").text("name", ATTR_NAME, EXTENSION_APP_ACTION)
        if (build.app.launcher) launcherFilter()
        build.app.opens.forEach(::openFilter)
    }
    return module
}

private fun ResXmlElement.launcherFilter() {
    newElement("intent-filter").apply {
        newElement("action").text("name", ATTR_NAME, "android.intent.action.MAIN")
        newElement("category").text("name", ATTR_NAME, "android.intent.category.LAUNCHER")
    }
}

private fun ResXmlElement.openFilter(handler: FileHandler) {
    newElement("intent-filter").apply {
        text("label", ATTR_LABEL, handler.label)
        handler.actions.flatMap { it.intentActions }.forEach { newElement("action").text("name", ATTR_NAME, it) }
        newElement("category").text("name", ATTR_NAME, "android.intent.category.DEFAULT")
        handler.mimeTypes.forEach { newElement("data").text("mimeType", ATTR_MIME_TYPE, it) }
    }
}

val OpenAction.intentActions: List<String>
    get() =
        when (this) {
            OpenAction.VIEW -> listOf("android.intent.action.VIEW")
            OpenAction.SHARE -> listOf("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE")
            // Deprecated in the SDK, and still sent by file managers that open an APK as an install.
            OpenAction.INSTALL -> listOf("android.intent.action.INSTALL_PACKAGE")
        }

/** The shape on the user's colour, which launchers with themed icons draw in their own way. Returns its id. */
private fun PackageBlock.addIcon(module: ApkModule, look: IconLook): Int {
    val shape = getOrCreate("-xxxhdpi", "drawable", "icon_shape").apply { setValueAsString(ICON_SHAPE) }.resourceId
    val background = addColor("icon_background", BACKGROUND_DEFAULT, look.background)
    val shapeColor = addColor("icon_shape", SHAPE_DEFAULT, look.shape)

    val document = ResXmlDocument()
    document.setPackageBlock(this)
    document.newElement("adaptive-icon").apply {
        newElement("background").reference("drawable", ATTR_DRAWABLE, background)
        newElement("foreground").newElement("bitmap").apply {
            reference("src", ATTR_SRC, shape)
            reference("tint", ATTR_TINT, shapeColor)
        }
        newElement("monochrome").reference("drawable", ATTR_DRAWABLE, shape)
    }
    document.refreshFull()
    module.add(ByteInputSource(document.bytes, ICON_XML))
    return getOrCreate("-anydpi", "drawable", "icon").apply { setValueAsString(ICON_XML) }.resourceId
}

private fun PackageBlock.addColor(name: String, default: Int, system: Int): Int {
    getOrCreate("-v31", "color", name).setValueAsReference(system)
    return getOrCreate("", "color", name).apply { setValueAsRaw(ValueType.COLOR_ARGB8, default) }.resourceId
}

private fun ResXmlElement.text(name: String, id: Int, value: String) {
    getOrCreateAndroidAttribute(name, id).setValueAsString(value)
}

private fun ResXmlElement.reference(name: String, id: Int, resource: Int) {
    getOrCreateAndroidAttribute(name, id).setTypeAndData(ValueType.REFERENCE, resource)
}

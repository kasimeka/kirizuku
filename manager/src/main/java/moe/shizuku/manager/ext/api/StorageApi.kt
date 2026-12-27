package moe.shizuku.manager.ext.api

import android.content.Context
import java.io.File
import java.io.IOException
import moe.shizuku.manager.ext.stored.ExtensionFiles
import moe.shizuku.manager.ext.stored.ExtensionFolder
import moe.shizuku.manager.ext.stored.Gallery
import moe.shizuku.manager.ext.stored.GalleryKind
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.files.mimeOf
import moe.shizuku.manager.toolbox.files.shareUris

private const val NAME_LENGTH_MAX = 200
private const val NAMES_MAX = 256
private val GALLERY_FOLDER = Regex("(DCIM|Pictures)(/[^/.][^/]*)*")

/** The files of the extension itself, below [ExtensionFiles]. */
internal fun storageApi(app: Context): ApiNamespace =
    apiNamespace("storage") {
        on("write") {
            val name = newFileName()
            val file = source().use { bytes -> saving { folder(app).write(name, bytes) } }
            stored(app, file)
        }
        on("open") { record("stream" to handOver(saving { named(app, args.text("name")).inputStream() }).lua()) }
        on("list") { folder(app).list().pageOf(args.page(LIST_ROWS_MAX)) { stored(app, it) } }
        on("share") {
            shareUris(app, args.texts("names", NAMES_MAX).map { ExtensionFiles.uriOf(app, named(app, it)) })
            LuaValue.Nil
        }
        on("delete") {
            args
                .texts("names", NAMES_MAX)
                .map { named(app, it) }
                .forEach {
                    if (!it.delete()) refuse(ApiErrorCode.FAILED, "could not delete ${it.name}")
                }
            LuaValue.Nil
        }
    }

internal fun galleryApi(app: Context): ApiNamespace {
    val gallery = Gallery(app)
    return apiNamespace("gallery") {
        on("save") {
            val name = newFileName()
            val folder =
                args.text("folder").takeIf(GALLERY_FOLDER::matches)
                    ?: refuse(ApiErrorCode.INVALID, "'folder' must be in DCIM or Pictures")
            val mimeType = mimeOf(name)
            val kind = GalleryKind.of(mimeType) ?: refuse(ApiErrorCode.INVALID, "'name' is not of a picture or a video")
            val saved = source().use { bytes -> saving { gallery.save(kind, mimeType, folder, name, bytes) } }
            context.pickedUris.add(listOf(saved.uri.toString()))
            record(
                "uri" to saved.uri.toString().lua(),
                "path" to saved.path.lua(),
                "name" to saved.name.lua(),
                "size_bytes" to saved.sizeBytes.lua(),
            )
        }
    }
}

private fun ApiCall.newFileName(): String =
    args.text("name", NAME_LENGTH_MAX).takeIf(ExtensionFolder::isFileName)
        ?: refuse(ApiErrorCode.INVALID, "'name' is not a file name")

private fun ApiCall.folder(app: Context): ExtensionFolder = ExtensionFiles.folder(app, context.extensionId)

private fun ApiCall.named(app: Context, name: String): File =
    folder(app).find(name) ?: refuse(ApiErrorCode.NOT_FOUND, "there is no file '$name'")

private fun ApiCall.stored(app: Context, file: File): LuaValue {
    val uri = ExtensionFiles.uriOf(app, file).toString()
    context.pickedUris.add(listOf(uri))
    return record(
        "uri" to uri.lua(),
        "name" to file.name.lua(),
        "size_bytes" to file.length().lua(),
        "modified" to file.lastModified().lua(),
    )
}

private inline fun <T> saving(work: () -> T): T =
    try {
        work()
    } catch (e: IOException) {
        refuse(ApiErrorCode.FAILED, e.message ?: "the file could not be read or written")
    }

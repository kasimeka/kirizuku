package moe.shizuku.manager.ext.stored

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.InputStream
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.StoredFiles
import moe.shizuku.manager.storage.file

/** A folder per extension. They stay when it is uninstalled: only the user knows what they are worth. */
internal val STORED_EXTENSION_FILES = StoredFiles("extension_files", Area.CREDENTIAL, Keeping.KEPT)

/** The files that extensions keep in the app's own storage, which no other app sees until the user shares one. */
internal object ExtensionFiles {
    fun folder(context: Context, extension: ExtensionId): ExtensionFolder =
        ExtensionFolder(File(STORED_EXTENSION_FILES.file(context), extension.value))

    fun uriOf(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun find(context: Context, extension: ExtensionId, uri: String): File? =
        folder(context, extension).list().firstOrNull { uriOf(context, it).toString() == uri }

    fun owns(context: Context, extension: ExtensionId, uri: String): Boolean = find(context, extension, uri) != null
}

internal class ExtensionFolder(private val folder: File) {
    /** By name, the last first. One that is still being written is not in it. */
    fun list(): List<File> =
        folder.listFiles().orEmpty().filter { it.isFile && !it.name.startsWith('.') }.sortedByDescending { it.name }

    /** Null for a name that is not of a file here, or could not be. */
    fun find(name: String): File? = list().firstOrNull { it.name == name }

    /** The file is there whole or not at all. */
    @Throws(IOException::class)
    fun write(name: String, from: InputStream): File {
        require(isFileName(name)) { "'$name' is not a file name" }
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("the folder for it could not be made")
        val unfinished = File.createTempFile(".unfinished", null, folder)
        val file = File(folder, name)
        try {
            unfinished.outputStream().use { copyAll(from, it) }
            if (!unfinished.renameTo(file)) throw IOException("the new file could not be named")
            return file
        } finally {
            val _ = unfinished.delete()
        }
    }

    companion object {
        /** A dot in front marks one that is unfinished. */
        fun isFileName(name: String): Boolean =
            name.isNotBlank() && !name.startsWith('.') && '/' !in name && '\u0000' !in name
    }
}

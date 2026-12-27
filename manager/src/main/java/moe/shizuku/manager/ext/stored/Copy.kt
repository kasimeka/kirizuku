package moe.shizuku.manager.ext.stored

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val COPY_BYTES = 64 * 1024

/** The number of bytes copied. */
@Throws(IOException::class)
internal fun copyAll(from: InputStream, to: OutputStream): Long = from.copyTo(to, COPY_BYTES)

package moe.shizuku.manager.storage

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** The only way to the app's own files and preferences, so that whatever is stored has a [StoredItem]. */
class AndroidFiles(context: Context) : AppFiles {
    private val credential = context.applicationContext
    private val device by lazy { credential.createDeviceProtectedStorageContext() }

    override fun preferences(name: String, area: Area): SharedPreferences =
        storage(area).getSharedPreferences(name, Context.MODE_PRIVATE)

    /** The shared storage can be away, and the app's own then stands in. */
    override fun root(area: Area): File =
        storage(area).run { if (area == Area.EXTERNAL) getExternalFilesDir(null) ?: filesDir else filesDir }

    private fun storage(area: Area): Context =
        when (area) {
            Area.DEVICE -> device
            Area.CREDENTIAL,
            Area.EXTERNAL -> credential
        }
}

fun StoredPreferences.open(context: Context): SharedPreferences = AndroidFiles(context).preferences(name, area)

fun StoredFiles.file(context: Context): File = File(AndroidFiles(context).root(area), name)

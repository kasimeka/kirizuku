package moe.shizuku.manager.ui.component

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Labels already read. `loadLabel` opens the app's resources, and the lists sort and search by label on every change,
 * so each app's is read once per install and language. Bounded by [LABEL_CACHE_MAX]: past it, it starts over.
 */
private object AppLabels {
    const val LABEL_CACHE_MAX = 4096

    private val labels = ConcurrentHashMap<String, String>()

    @Volatile private var language = ""

    fun of(pm: PackageManager, pi: PackageInfo): String {
        val now = Locale.getDefault().toLanguageTag()
        if (now != language || labels.size >= LABEL_CACHE_MAX) {
            labels.clear()
            language = now
        }
        // An update can change the label, and a work profile's copy is a different app.
        val key = "${pi.packageName}#${pi.applicationInfo?.uid}#${pi.lastUpdateTime}"
        return labels.getOrPut(key) {
            runCatching { pi.applicationInfo?.loadLabel(pm)?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: pi.packageName
        }
    }
}

/** The label, or the package name when there is no application record to read one from. */
fun appLabel(pm: PackageManager, pi: PackageInfo): String = AppLabels.of(pm, pi)

/** Reads every label ahead, off the main thread, so a list's first sort does not. */
suspend fun warmAppLabels(pm: PackageManager, apps: List<PackageInfo>) {
    withContext(Dispatchers.IO) {
        apps.forEach {
            val _ = appLabel(pm, it)
        }
    }
}

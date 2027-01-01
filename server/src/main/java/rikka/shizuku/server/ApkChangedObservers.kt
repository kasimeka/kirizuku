package rikka.shizuku.server

import android.os.FileObserver
import java.io.File
import java.util.Collections
import java.util.concurrent.CopyOnWriteArraySet
import rikka.shizuku.server.ktx.workerHandler

interface ApkChangedListener {
    fun onApkChanged()
}

/** inotify's IN_IGNORED: the watch was removed, by the observer being stopped or the folder going away. */
private const val IN_IGNORED = 0x00008000

private const val APK_NAME = "base.apk"

private val observers = Collections.synchronizedMap(HashMap<String, ApkChangedObserver>())

/** After the news, for an old APK that is deleted only once the package manager has told of the new one. */
private val LOOKS_MS = longArrayOf(0L, 1000L, 5000L)

object ApkChangedObservers {

    private val packageNews = lazy { PackageNews.follow(::lookSoon) }

    private val look = Runnable(::lookAgain)

    /**
     * Looks a few times over [LOOKS_MS] whether a watched APK is gone: for where the watch itself is refused, and the
     * package manager's news or a process that ended is the only sign.
     */
    fun lookSoon() {
        workerHandler.removeCallbacks(look)
        LOOKS_MS.forEach {
            val _ = workerHandler.postDelayed(look, it)
        }
    }

    private fun lookAgain() {
        synchronized(observers) { observers.values.toList() }.forEach { it.goneIfDeleted() }
    }

    /**
     * Starts watching the folder that holds [apkPath] and adds [listener].
     *
     * Returns false, watching nothing, when the APK is not there: its deletion has passed or it has not come yet, and
     * no event would tell of either.
     */
    @JvmStatic
    fun start(apkPath: String, listener: ApkChangedListener): Boolean {
        // inotify watches the inode, and while a process still holds the file DELETE_SELF is not triggered, so the
        // parent folder is watched instead.
        val path = File(apkPath).parent ?: return false
        packageNews.value
        return synchronized(observers) {
            val observer = observers[path] ?: watch(path)
            val _ = observer?.addListener(listener)
            // Asked once it is watched, so that a deletion before this is seen here and one after it is told.
            val isThere = observer != null && File(apkPath).exists()
            if (!isThere) stop(listener)
            isThere
        }
    }

    /** A new observer on [path], registered and watching, or null when the folder is not there. */
    private fun watch(path: String): ApkChangedObserver? =
        if (File(path).isDirectory) {
            ApkChangedObserver(path).also {
                observers[path] = it
                it.startWatching()
            }
        } else {
            null
        }

    /**
     * Removes [listener] from every observer and stops any observer left without listeners.
     *
     * The map is synchronized while it is iterated because an APK event removes its own observer from another thread.
     */
    @JvmStatic
    fun stop(listener: ApkChangedListener) {
        synchronized(observers) {
            val iterator = observers.entries.iterator()
            while (iterator.hasNext()) {
                val observer = iterator.next().value
                observer.removeListener(listener)

                if (!observer.hasListeners()) {
                    iterator.remove()
                    observer.stopWatching()
                }
            }
        }
    }
}

/** Watches one APK folder for a `base.apk` deletion. */
class ApkChangedObserver(private val path: String) : FileObserver(File(path), DELETE) {

    private val listeners = CopyOnWriteArraySet<ApkChangedListener>()

    /** Adds [listener], returning false when it was already registered. */
    fun addListener(listener: ApkChangedListener): Boolean {
        return listeners.add(listener)
    }

    /** Removes [listener], returning false when it was not registered. */
    fun removeListener(listener: ApkChangedListener): Boolean {
        return listeners.remove(listener)
    }

    /** True while at least one listener still needs this observer. */
    fun hasListeners(): Boolean {
        return listeners.isNotEmpty()
    }

    /**
     * Stops the watch on a `base.apk` deletion, removes this observer from the shared map, and tells every listener.
     */
    override fun onEvent(event: Int, path: String?) {
        if ((event and IN_IGNORED) != 0 || path == null) {
            return
        }

        if (path == APK_NAME) gone()
    }

    internal fun goneIfDeleted() {
        if (!File(path, APK_NAME).exists()) gone()
    }

    /** Once: the folder's event and the package manager's news both tell of it. */
    private fun gone() {
        // Out of the map as well, or a later start() for the same folder would be handed this stopped observer back
        // and the new listener would never hear anything.
        if (!observers.remove(path, this)) return
        stopWatching()
        ArrayList(listeners).forEach { it.onApkChanged() }
    }
}

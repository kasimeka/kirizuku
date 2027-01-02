package moe.shizuku.manager.ext.foreground

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import java.io.IOException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.manage.HidingForeground
import moe.shizuku.manager.utils.guardedScope
import rikka.shizuku.UserServices
import rikka.shizuku.protocol.UserServiceId
import rikka.shizuku.protocol.UserServiceOptions

/** A second look, in case the first still names the app that is being left. */
private const val SETTLE_MS = 400L

/** Which app is in front, as it changes. */
internal fun frontChanges(context: Context): Flow<Front> = frontLooks(context).distinctUntilChanged()

/**
 * Which app is in front, read when the system says that it may have changed, and so the same one more than once. Fails
 * when nothing says so any more.
 */
internal fun frontLooks(context: Context): Flow<Front> = channelFlow {
    sharedLooks(context.applicationContext)
        .map { it.getOrThrow() }
        .conflate()
        .collectLatest {
            send(front(context))
            delay(SETTLE_MS)
            send(front(context))
        }
}

/** Blocking. */
internal fun front(context: Context): Front =
    Front(HidingForeground.readDump()?.let { FrontApp(it, isHome = it.packageName == homePackage(context)) })

private fun homePackage(context: Context): String? =
    context.packageManager
        .resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        ?.activityInfo
        ?.packageName

private val watching = guardedScope()
private lateinit var shared: Flow<Result<Unit>>

/** One watch for the whole app: the process that runs as the shell tells only the last one that asked it. */
@Synchronized
private fun sharedLooks(context: Context): Flow<Result<Unit>> {
    if (!::shared.isInitialized) {
        shared =
            observed(context)
                .map { Result.success(it) }
                .catch { emit(Result.failure(it)) }
                .shareIn(watching, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    }
    return shared
}

/** Once at first, then whenever an app's process gains or loses its foreground activities. */
private fun observed(context: Context): Flow<Unit> = callbackFlow {
    val options =
        UserServiceOptions(
            id =
                UserServiceId(
                    ComponentName(context.packageName, FrontObserverService::class.java.name),
                    "kirizuku-front-observer",
                ),
            processNameSuffix = "front_observer",
            versionCode = BuildConfig.VERSION_CODE,
            debuggable = BuildConfig.DEBUG,
            lifetime = WhileBound,
        )
    val callback =
        object : IFrontCallback.Stub() {
            override fun onMaybeChanged() {
                trySend(Unit)
            }
        }
    val connection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val isObserving = runCatching { IFrontObserver.Stub.asInterface(binder).start(callback) }
                if (isObserving.getOrDefault(false)) trySend(Unit)
                else close(IOException("the process observer was refused", isObserving.exceptionOrNull()))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                close(IOException("the process observer has gone"))
            }
        }
    runCatching { UserServices.bind(options, connection) }.onFailure { close(it) }
    awaitClose {
        val _ = runCatching { UserServices.remove(options.id) }
    }
}

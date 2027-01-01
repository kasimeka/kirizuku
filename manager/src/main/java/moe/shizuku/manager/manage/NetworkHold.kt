package moe.shizuku.manager.manage

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.Keys
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.log.HoldEvent
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.NotificationId
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.utils.createChannelCompat
import moe.shizuku.manager.utils.guardedScope
import moe.shizuku.manager.utils.notificationManager
import moe.shizuku.manager.utils.pendingActivity
import rikka.shizuku.server.RadioHold
import rikka.shizuku.server.readKernelBootId

/**
 * [holders] want the phone offline after a restart until each is ready; [ready] are those that are, since this boot.
 */
internal data class Holds(val holders: Set<ExtensionId>, val ready: Set<ExtensionId>) {
    val waitingFor: Set<ExtensionId>
        get() = holders - ready

    /** The phone waits for a new one from the next restart on, not now. */
    fun with(id: ExtensionId): Holds = if (id in holders) this else Holds(holders + id, ready + id)

    fun withReady(id: ExtensionId): Holds = if (id in holders) copy(ready = ready + id) else this

    fun only(kept: (ExtensionId) -> Boolean): Holds =
        Holds(holders.filterTo(mutableSetOf(), kept), ready.filterTo(mutableSetOf(), kept))
}

/**
 * Keeps the phone offline from a shutdown until every extension that asked for it is ready. The server turns Wi-Fi and
 * mobile data off as the phone shuts down ([RadioHold]), and this turns those on again that were on.
 *
 * Only for the phone's main user: there is one hold for the phone, and another user's copy of this app would end it.
 */
object NetworkHold {
    private const val CHANNEL = "network_hold"

    private val scope = guardedScope()
    private val records = Any()
    private val isWatched = AtomicBoolean()

    fun isForThisUser(): Boolean = UserHandleCompat.myUserId() == 0

    fun isSet(): Boolean = read().holders.isNotEmpty()

    fun isSetBy(id: ExtensionId): Boolean = id in read().holders

    /** Blocking. */
    fun isWaitingFor(id: ExtensionId, shell: Shell = ShizukuShell): Boolean =
        id in read().waitingFor && (look(shell) as? RadioHold.Phone.Held)?.isOverruled == false

    /** False when the server did not take it. Blocking. */
    @Synchronized
    fun set(context: Context, id: ExtensionId, shell: Shell = ShizukuShell): Boolean {
        val isTaken = shell.ok(RadioHold.commandToWant(true))
        if (isTaken) synchronized(records) { write(context, read().with(id)) }
        return isTaken
    }

    fun unset(context: Context, id: ExtensionId) = change(context) { holds -> holds.only { it != id } }

    fun ready(context: Context, id: ExtensionId) = change(context) { it.withReady(id) }

    /** Ends the holds of extensions that are off, gone, or no longer allowed one. */
    fun refresh(context: Context) {
        endIfStartNeedsWifi(context)
        if (context.isUserUnlockedCompat()) change(context) { holds -> holds.only { mayHold(context, it) } }
    }

    /** After a change to how Shizuku starts: a phone that is held could never let itself online again. */
    fun endIfStartNeedsWifi(context: Context) {
        if (isSet() && ShizukuReceiverStarter.startAfterRestartNeedsWifi()) {
            Log.event(HoldEvent(ENDED_NEEDS_WIFI))
            change(context) { holds -> holds.only { false } }
            val _ =
                scope.launch(Dispatchers.Main) {
                    Toast.makeText(context, R.string.network_hold_ended, Toast.LENGTH_LONG).show()
                }
        }
    }

    /** Lets a held phone online whoever is not ready, as the server that could do it goes. Blocking. */
    @Synchronized
    fun releaseForStop(context: Context, shell: Shell = ShizukuShell) {
        (look(shell) as? RadioHold.Phone.Held)?.let { release(context, it, shell) }
    }

    /** One that lasts, as a hold does. Root's for good allows ADB's too. */
    fun isAllowedForGood(context: Context, id: ExtensionId): Boolean =
        ExtensionHost.permissions(context).listGrants(id, PermissionLevel.ADB)[Capability.NETWORK_HOLD] == Permanent

    private fun mayHold(context: Context, id: ExtensionId): Boolean =
        ExtensionHost.isExtensionEnabled(context, id.value) &&
            ExtensionHost.find(id, context)?.manifest?.capabilities.orEmpty().contains(Capability.NETWORK_HOLD) &&
            isAllowedForGood(context, id)

    private fun change(context: Context, next: (Holds) -> Holds) {
        synchronized(records) {
            val before = read()
            val after = next(before)
            if (after != before) write(context, after)
        }
        // Not on the caller's thread: an extension's may not act as root.
        val _ = scope.launch { settle(context.applicationContext) }
    }

    /** Without a server the files are left for the next one's start, which comes here too. */
    @Synchronized
    internal fun settle(context: Context, shell: Shell = ShizukuShell) {
        if (!isForThisUser()) return
        val phone = look(shell) ?: return
        val holds = read()
        val _ = shell.ok(RadioHold.commandToWant(holds.holders.isNotEmpty()))
        when (phone) {
            Free -> context.notificationManager.cancel(NotificationId.NETWORK_HOLD.value)
            is Held ->
                if (phone.isOverruled || holds.waitingFor.isEmpty()) release(context, phone, shell) else tell(context)
        }
    }

    private fun look(shell: Shell): RadioHold.Phone? = RadioHold.phoneOf(shell.output(RadioHold.commandToLook()))

    private fun release(context: Context, phone: RadioHold.Phone.Held, shell: Shell) {
        val isDone = shell.ok(phone.release)
        Log.event(HoldEvent(if (isDone) RELEASED else NOT_RELEASED))
        if (isDone) context.notificationManager.cancel(NotificationId.NETWORK_HOLD.value)
    }

    /** Who was ready at an earlier boot is not ready at this one. */
    private fun read(): Holds {
        fun stored(key: String) = ShizukuSettings.getPreferences().getStringSet(key, null).orEmpty()
        val boot = bootId()
        return Holds(
            holders = stored(Keys.KEY_NETWORK_HOLDS).mapNotNullTo(mutableSetOf(), ExtensionId::parse),
            ready =
                stored(Keys.KEY_NETWORK_HOLDS_READY)
                    .filter { it.substringBefore(' ') == boot }
                    .mapNotNullTo(mutableSetOf()) { ExtensionId.parse(it.substringAfter(' ')) },
        )
    }

    private fun write(context: Context, holds: Holds) {
        val boot = bootId()
        ShizukuSettings.getPreferences().edit {
            putStringSet(Keys.KEY_NETWORK_HOLDS, holds.holders.mapTo(mutableSetOf()) { it.value })
            putStringSet(Keys.KEY_NETWORK_HOLDS_READY, holds.ready.mapTo(mutableSetOf()) { "$boot ${it.value}" })
        }
        ShizukuSettings.updateBootReceiver(context)
    }

    private fun bootId(): String = readKernelBootId()?.value.orEmpty()

    /** At a boot, before any server can say whether the phone is held. */
    fun tellAtBoot(context: Context) {
        val isWifiOff = Settings.Global.getInt(context.contentResolver, Settings.Global.WIFI_ON, 0) == 0
        val isOffline = context.getSystemService(ConnectivityManager::class.java).activeNetwork == null
        if (isWifiOff && isOffline && read().waitingFor.isNotEmpty()) tell(context)
    }

    private fun tell(context: Context) {
        val manager = context.notificationManager
        manager.createChannelCompat(
            CHANNEL,
            context.getString(R.string.network_hold),
            NotificationManager.IMPORTANCE_LOW,
        )
        watchForUser(context.applicationContext)
        val internet =
            context.pendingActivity(
                NotificationId.NETWORK_HOLD.value,
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        val text = textOf(context)
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentTitle(context.getString(R.string.network_hold_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(internet)
                .setOnlyAlertOnce(true)
                .addAction(0, context.getString(R.string.network_hold_turn_on), internet)
                .build()
        manager.notify(NotificationId.NETWORK_HOLD.value, notification)
    }

    /**
     * Turning the internet on by hand ends the hold, this time. Watched for as long as the process lives: a callback
     * that was registered anew for each look would be told of the same network each time.
     */
    private fun watchForUser(context: Context) {
        if (!isWatched.compareAndSet(false, true)) return
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        for (radio in listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR)) {
            val onConnected =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        context.notificationManager.cancel(NotificationId.NETWORK_HOLD.value)
                        val _ = scope.launch { settle(context) }
                    }
                }
            connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(radio).build(), onConnected)
        }
    }

    /** What an extension is called is known only after the first unlock. */
    private fun textOf(context: Context): String {
        if (!context.isUserUnlockedCompat()) return context.getString(R.string.network_hold_text_locked)
        val names = read().waitingFor.map { ExtensionHost.find(it, context)?.manifest?.name ?: it.value }.sorted()
        return context.getString(R.string.network_hold_text, names.joinToString())
    }
}

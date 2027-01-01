package moe.shizuku.manager.authorization

import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.edit
import kotlin.concurrent.thread
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.storage.Area
import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule
import moe.shizuku.manager.storage.StoredPreferences
import moe.shizuku.manager.storage.open
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.users.userPackage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.UserHandleCompat
import rikka.shizuku.Shizuku
import rikka.shizuku.server.PowerLevel
import rikka.shizuku.server.SavedGrant
import rikka.shizuku.server.SignerSha256
import rikka.shizuku.server.UserKind
import rikka.shizuku.server.checkSavedGrant
import rikka.shizuku.server.computePackageSignerSha256

/**
 * Uids mean nothing on another phone, so no file has them. On this one an app that takes over needs them: root that was
 * taken from an app, and that no root server was told of yet, would come back.
 */
internal val STORED_ROOT_GRANTS = StoredPreferences("root_grants", Area.DEVICE, listOf(KeyRule.Every(Keeping.PRIVATE)))

/** A switch about all apps, or all of a kind of user. */
internal sealed interface AccessSwitch {
    /** Never a number, which would be an app's. */
    val key: String

    data object Pause : AccessSwitch {
        override val key = "access_paused"
    }

    data class Serve(val kind: UserKind) : AccessSwitch {
        override val key = "access_served_${kind.wire}"
    }

    companion object {
        val all: List<AccessSwitch> = listOf(Pause) + UserKind.SWITCHABLE.map(::Serve)
    }
}

/** What the user decided about root for one uid. */
internal data class RootChoice(
    val isAllowed: Boolean,
    /** The apps that were meant: a uid can be another app's later. */
    val packages: Set<String>,
    /** Whether the server that runs as root, which goes by its own record, has it too. */
    val isTold: Boolean,
    /** Who signed the app that root was given to: another one can have its name and uid later. */
    val signer: SignerSha256? = null,
    /**
     * Whether ADB was allowed with root. An app that may not use it any more lost both since, maybe in the kirizuku of
     * another user of the phone, which cannot change this record.
     */
    val hasAdb: Boolean = false,
) {
    /** Taking root away needs no app that is still there; giving it does. */
    fun fits(packagesNow: Set<String>): Boolean = !isAllowed || packages.any { it in packagesNow }

    /** What is left of it with the signer that the app has now, null for one that cannot be read. */
    fun standsFor(signerNow: SignerSha256?): SavedGrant =
        if (isAllowed) checkSavedGrant(signer, signerNow) else SavedGrant.Holds

    fun stored(): String =
        listOf(
                if (isAllowed) ALLOWED else DENIED,
                if (isTold) TOLD else UNTOLD,
                packages.joinToString(PACKAGE_MARK),
                signer?.hex.orEmpty(),
                if (hasAdb) WITH_ADB else "",
            )
            .joinToString(FIELD_MARK)

    companion object {
        private const val ALLOWED = "allowed"
        private const val DENIED = "denied"
        private const val TOLD = "told"
        private const val UNTOLD = "untold"
        private const val FIELD_MARK = "|"
        private const val PACKAGE_MARK = ","
        private const val WITH_ADB = "adb"
        private const val FIELDS = 5

        /** Null for anything that [stored] did not write. */
        fun parse(stored: String): RootChoice? {
            val fields = stored.split(FIELD_MARK)
            if (fields.size != FIELDS) return null
            val (allowed, told, packages) = fields
            val (signedBy, adb) = fields.takeLast(2)
            val signer = SignerSha256.parseOrNull(signedBy)
            if (allowed !in setOf(ALLOWED, DENIED) || told !in setOf(TOLD, UNTOLD)) return null
            if (adb !in setOf(WITH_ADB, "")) return null
            if (signer == null && signedBy.isNotEmpty()) return null
            return RootChoice(
                isAllowed = allowed == ALLOWED,
                packages = packages.split(PACKAGE_MARK).filter { it.isNotEmpty() }.toSet(),
                isTold = told == TOLD,
                signer = signer,
                hasAdb = adb == WITH_ADB,
            )
        }
    }
}

/** What a server that runs as root has yet to be told, for the apps that are there now. */
internal fun Map<Int, RootChoice>.untold(packagesNow: Map<Int, Set<String>>): Map<Int, RootChoice> =
    filter { (uid, choice) ->
        !choice.isTold && choice.fits(packagesNow[uid].orEmpty())
    }

/** Those whose yes is over, as they may [useAdb] no more. */
internal fun Map<Int, RootChoice>.overtaken(useAdb: Set<Int>): Set<Int> =
    filter { (uid, choice) -> choice.isAllowed && choice.hasAdb && uid !in useAdb }.keys

/** The uids that may use Shizuku as root, as far as they still are the apps that were meant. */
internal fun Map<Int, RootChoice>.allowed(packagesNow: Map<Int, Set<String>>): Set<Int> =
    filter { (uid, choice) -> choice.isAllowed && choice.fits(packagesNow[uid].orEmpty()) }.keys

/**
 * What is kept once a server that runs as root was told what it took, and has [allowed] these for good. Nothing changes
 * for the users that [packagesNow] has no app of: Shizuku does not serve them, so their apps were not listed.
 */
internal fun Map<Int, RootChoice>.settled(
    allowed: Set<Int>,
    packagesNow: Map<Int, Set<String>>,
): Map<Int, RootChoice> {
    val listed = packagesNow.keys.map(UserId::ofUid).toSet()
    val notListed = filter { (uid, choice) -> UserId.ofUid(uid) !in listed && (!choice.isTold || uid in allowed) }
    return allowed.associateWith { RootChoice(isAllowed = true, packagesNow[it].orEmpty(), isTold = true) } +
        untold(packagesNow).filterNot { (uid, choice) -> choice.isAllowed && uid in allowed } +
        notListed
}

/** Those that the server took; what one that is not root's took is as good as untold. */
internal fun Map<Int, RootChoice>.taken(tell: (Int, Boolean) -> Boolean, isRoots: () -> Boolean): Map<Int, RootChoice> =
    filter { (uid, choice) ->
        tell(uid, choice.isAllowed) && isRoots()
    }

/**
 * Those of [listed] that root can be given to, as Android itself describes them, which [own] asks. A process of the
 * shell's can stand in for a server that does not run as root, and list its app under another one's name. Android tells
 * of no other user's apps: they ask once root runs.
 */
internal fun confirmed(
    listed: List<PackageInfo>,
    isRootServer: Boolean,
    own: (UserPackage) -> PackageInfo?,
): List<PackageInfo> =
    if (isRootServer) {
        listed
    } else {
        listed.mapNotNull { app ->
            app.userPackage()?.let(own)?.takeIf { it.applicationInfo?.uid == app.applicationInfo?.uid }
        }
    }

internal fun List<PackageInfo>.packagesByUid(): Map<Int, Set<String>> =
    groupBy { it.applicationInfo?.uid ?: -1 }.mapValues { (_, apps) -> apps.map { it.packageName }.toSet() }

/**
 * Who may use Shizuku as root. The server that runs as root has the record that counts, in a file that only root can
 * write. This is what the app shows of it while another server runs or none, and what it has to tell the next one.
 */
internal object RootGrants {
    val rootServer = RootServer()

    private val prefs: SharedPreferences by lazy {
        STORED_ROOT_GRANTS.open(ShizukuApplication.appContext)
    }

    /** Settles this record with every server that runs as root, as soon as it is there. */
    fun follow() {
        ShizukuStateMachine.addListener { state ->
            if (state == ShizukuStateMachine.State.RUNNING) thread(name = "root-grants") { sync() }
        }
    }

    /** Who lost root, and no server that runs as root knows yet. */
    fun takenUntold(): Set<Int> = read().filterValues { !it.isTold && !it.isAllowed }.keys

    fun hasRootServer(): Boolean = rootServer.isBehind(Shizuku.binder)

    /** Blocking. Without a server that runs as root there is nothing to settle. */
    @Synchronized
    fun sync() {
        if (!hasRootServer()) return allowAdb()
        tellAccess()
        // By itself, as listing the apps takes a while and can fail.
        tell(read().filterValues { !it.isTold && !it.isAllowed })
        val packages =
            runCatching { AuthorizationManager.getPackages(emptyList()) }.getOrNull()?.packagesByUid() ?: return
        val useAdb = AuthorizationManager.grantedAt(PowerLevel.ADB) ?: return
        val overtaken = read().filterValues { !it.isTold }.overtaken(useAdb)
        prefs.edit { overtaken.forEach { remove("$it") } }
        val given = read().untold(packages).filterValues { it.isAllowed }
        val standing = given.mapValues { (uid, choice) -> choice.standsFor(signerOf(uid, choice.packages)) }
        prefs.edit {
            standing.filterValues { it is SavedGrant.Void || it is SavedGrant.Adopt }.keys.forEach { remove("$it") }
        }
        tell(given.filterKeys { standing[it] == SavedGrant.Holds })
        // Null when the server went meanwhile: what it was not told is then kept for the next one.
        val allowed = AuthorizationManager.grantedAt(PowerLevel.ROOT)
        if (allowed == null || !hasRootServer()) return
        val settled = read().settled(allowed, packages)
        prefs.edit {
            prefs.all.keys.filter { it.toIntOrNull() != null }.forEach { remove(it) }
            settled.forEach { (uid, choice) -> put(uid, choice) }
        }
    }

    /**
     * A server that does not run as root took this. The next one that does keeps to its own record, which only root can
     * write, until it is told. By the main user's kirizuku alone: another one could tell it years later.
     */
    @Synchronized
    fun accessChosen(switch: AccessSwitch, isOn: Boolean) = prefs.edit {
        if (hasRootServer()) remove(switch.key) else if (UserHandleCompat.myUserId() == 0) putBoolean(switch.key, isOn)
    }

    /** The server took a yes from a prompt, so a "no" from before that it was not told of is over. */
    @Synchronized
    fun allowedByPrompt(uid: Int) {
        if (hasRootServer()) prefs.edit { remove("$uid") }
    }

    private fun tellAccess() {
        val chosen = prefs.all
        val taken =
            AccessSwitch.all.filter { switch ->
                val isOn = chosen[switch.key] as? Boolean
                isOn != null && AuthorizationManager.tellAccess(switch, isOn) && hasRootServer()
            }
        prefs.edit { taken.forEach { remove(it.key) } }
    }

    /** What was allowed while no server ran, which is what a server over ADB can take of it. */
    private fun allowAdb() {
        read()
            .filterValues { it.isAllowed && !it.isTold && !it.hasAdb }
            .filter { (uid, choice) -> choice.standsFor(signerOf(uid, choice.packages)) == SavedGrant.Holds }
            .filterKeys { AuthorizationManager.setGrantedAt(PowerLevel.ADB, it, true) }
            .forEach { (uid, choice) -> prefs.edit { put(uid, choice.copy(hasAdb = true)) } }
    }

    private fun tell(choices: Map<Int, RootChoice>) {
        // Asked after each one: a binder that is still root's was root's when it took the choice.
        val taken =
            choices.taken(
                { uid, allowed -> AuthorizationManager.setGrantedAt(PowerLevel.ROOT, uid, allowed) },
                ::hasRootServer,
            )
        prefs.edit { taken.forEach { (uid, choice) -> put(uid, choice.copy(isTold = true)) } }
    }

    /** Blocking. Those of [apps] that may use Shizuku as root. */
    @Synchronized
    fun allowed(apps: List<PackageInfo>): Set<Int> {
        sync()
        return read().allowed(apps.packagesByUid())
    }

    /**
     * Blocking. Root can do all that ADB can, so allowing root allows ADB with it. Nothing is allowed while the app's
     * signer cannot be read: nobody could tell later that it is still the same app.
     */
    @Synchronized
    fun set(uid: Int, packages: Set<String>, allowed: Boolean) {
        val signer = if (allowed) signerOf(uid, packages) ?: return else null
        prefs.edit { put(uid, RootChoice(allowed, packages, isTold = false, signer)) }
        allowAdb()
        sync()
    }

    /** What may not use ADB may not use root: for a server that does not run as root, which cannot see to it. */
    @Synchronized
    fun adbRevoked(uid: Int) = prefs.edit { put(uid, RootChoice(isAllowed = false, emptySet(), isTold = false)) }

    /** Blocking. Apps that share a uid share their signer too. */
    private fun signerOf(uid: Int, packages: Set<String>): SignerSha256? =
        packages
            .firstNotNullOfOrNull { name ->
                val app = UserPackage(UserId.ofUid(uid), name)
                InstalledPackages.one(ShizukuApplication.appContext, app, PackageManager.GET_SIGNING_CERTIFICATES)
                    ?.takeIf { it.applicationInfo?.uid == uid }
            }
            ?.signingInfo
            ?.apkContentsSigners
            ?.map { it.toByteArray() }
            ?.let(::computePackageSignerSha256)

    private fun SharedPreferences.Editor.put(uid: Int, choice: RootChoice) = putString(uid.toString(), choice.stored())

    private fun read(): Map<Int, RootChoice> =
        prefs.all
            .mapNotNull { (key, value) ->
                val uid = key.toIntOrNull()
                val choice = (value as? String)?.let(RootChoice::parse)
                if (uid == null || choice == null) null else uid to choice
            }
            .toMap()
}

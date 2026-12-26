package moe.shizuku.manager.ext.store

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.api.publicApi
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.cap.AppCoreFunctions
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.ExtensionPrefs
import moe.shizuku.manager.ext.cap.userLanguageTags
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionLogEvent
import moe.shizuku.manager.ext.runtime.ExtensionLogger
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.vm.LuaError
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.ExtensionWhat
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.WatchCause
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.FirewallList
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.RotationLock
import moe.shizuku.manager.manage.RotationOverride
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.toolbox.BackupApps
import moe.shizuku.manager.toolbox.BackupFile
import moe.shizuku.manager.toolbox.ForegroundHold
import moe.shizuku.manager.toolbox.SliceBackup
import moe.shizuku.manager.toolbox.WatchNotice
import moe.shizuku.manager.toolbox.WhenAbsent
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAliveService
import moe.shizuku.manager.toolbox.activities.Activities
import moe.shizuku.manager.toolbox.autostart.AutoStartGate
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold
import moe.shizuku.manager.toolbox.ringerlock.RingerLock
import moe.shizuku.manager.toolbox.ringerlock.RingerLockService
import moe.shizuku.manager.toolbox.shell.ShellBookmarks
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

interface ExtensionLifecycle {
    fun wantsTheUnlock(): Boolean = false

    fun start(context: Context, cause: WatchCause) = Unit
}

/** Single host facade for loading, executing, and managing Lua extensions across UI, tiles, and widgets. */
object ExtensionHost {
    private val switchRegistry = mutableMapOf<String, LabSwitch>()
    private val foregroundHoldRegistry = mutableListOf<Pair<ExtensionId, ForegroundHold>>()
    private val backupRegistry = mutableListOf<SliceBackup>()
    private val lifecycleRegistry = mutableListOf<Pair<ExtensionId, ExtensionLifecycle>>()
    private val activeSessions = mutableMapOf<ExtensionId, ExtensionSession>()
    private val extensionLogger = ExtensionLogger { event, id, ctx ->
        val what =
            when (event) {
                ExtensionLogEvent.LOADED -> ExtensionWhat.LOADED
                ExtensionLogEvent.UNLOADED -> ExtensionWhat.UNLOADED
                ExtensionLogEvent.LOAD_FAILED -> ExtensionWhat.LOAD_FAILED
                ExtensionLogEvent.RUNTIME_ERROR -> ExtensionWhat.RUNTIME_ERROR
                ExtensionLogEvent.BUDGET_EXCEEDED -> ExtensionWhat.BUDGET_EXCEEDED
                ExtensionLogEvent.HOST_CALL_FAILED -> ExtensionWhat.HOST_CALL_FAILED
                ExtensionLogEvent.PERMISSION_PROMPTED -> ExtensionWhat.PERMISSION_PROMPTED
                ExtensionLogEvent.PERMISSION_GRANTED -> ExtensionWhat.PERMISSION_GRANTED
                ExtensionLogEvent.PERMISSION_DENIED -> ExtensionWhat.PERMISSION_DENIED
                ExtensionLogEvent.HOOK_FAILED -> ExtensionWhat.HOOK_FAILED
                ExtensionLogEvent.INSTALLED -> ExtensionWhat.INSTALLED
                ExtensionLogEvent.REMOVED -> ExtensionWhat.REMOVED
            }
        Log.event(
            ExtensionEvent(
                what = what,
                extension = id,
                detail = ctx.detail,
                slice = ctx.slice,
                method = ctx.method,
                hook = ctx.hook,
            )
        )
    }

    @Volatile private var builtInsInitialized = false
    private val serverStartDispatched = AtomicBoolean(false)
    @Volatile private var storeRef: ExtensionStore? = null
    @Volatile private var permissionsRef: ExtensionPermissions? = null
    @Volatile private var registryRef: CapabilityRegistry? = null
    @Volatile private var runnerRef: ExtensionHeadlessRunner? = null

    fun initBuiltIns(context: Context) {
        if (builtInsInitialized) return
        synchronized(this) {
            if (builtInsInitialized) return
            val app = context.applicationContext
            val effective = store(app).listEffective().associateBy { it.manifest.id.value }
            effective["firewall"]?.let { fw ->
                switchRegistry["firewall"] =
                    ExtensionLabSwitch(fw.manifest.id, fw.manifest.icon, "FIREWALL", R.string.firewall)
            }
            effective["autostart"]?.let { ext ->
                switchRegistry["autostart"] =
                    ExtensionLabSwitch(ext.manifest.id, ext.manifest.icon, "AUTOSTART", R.string.tab_autostart)
            }
            effective["forcedark"]?.let { ext ->
                switchRegistry["forcedark"] =
                    ExtensionLabSwitch(ext.manifest.id, ext.manifest.icon, "FORCE_DARK", R.string.tab_force_dark)
            }
            backupRegistry.add(
                SliceBackup(
                    apps =
                        object : BackupApps {
                            override val key = "autostart"

                            override fun read() = AppOps.readOpDeniedInstalled(AutoStartGate.OP)

                            override fun write(app: UserPackage, on: Boolean) {
                                val _ = AppOps.setOpBlocked(app, AutoStartGate.OP, on)
                            }
                        }
                )
            )
            backupRegistry.add(
                SliceBackup(excludedKeys = setOf("ringer_lock_mode"), afterRestore = RingerLockService::refresh)
            )
            backupRegistry.add(SliceBackup(excludedKeys = setOf("force_dark_applied", "force_dark_saved_night_mode")))
            backupRegistry.add(
                SliceBackup(
                    files = listOf(BackupFile("accessibility", AccessibilityKeepAlive.FILE, WhenAbsent.CLEAR)),
                    afterRestore = AccessibilityKeepAliveService::refresh,
                )
            )
            backupRegistry.add(SliceBackup(excludedKeys = setOf("activities_assistant_backup")))
            backupRegistry.add(
                SliceBackup(files = listOf(BackupFile("bookmarks", ShellBookmarks.PREFS, WhenAbsent.KEEP)))
            )
            foregroundHoldRegistry.add(
                requireNotNull(ExtensionId.parse("forcedark")) to
                    object : ForegroundHold {
                        override fun hasWork() = ForceDark.hasWorkToDo()

                        override fun applyFor(foreground: String?) = ForceDarkHold.applyFor(foreground)

                        override fun restore() = ForceDarkHold.restore()

                        override val passFailed = HidingWhat.FORCE_DARK_PASS_FAILED

                        override fun notice() =
                            WatchNotice(
                                R.string.force_dark_notification_title,
                                if (ForceDarkHold.isApplied()) {
                                    R.string.force_dark_notification_text
                                } else {
                                    R.string.force_dark_notification_watching
                                },
                            )
                    }
            )
            lifecycleRegistry.add(
                requireNotNull(ExtensionId.parse("ringerlock")) to
                    object : ExtensionLifecycle {
                        override fun wantsTheUnlock() = RingerLock.hasWorkToDo()

                        override fun start(context: Context, cause: WatchCause) =
                            RingerLockService.startIfEnabled(context, cause)
                    }
            )
            lifecycleRegistry.add(
                requireNotNull(ExtensionId.parse("activities")) to
                    object : ExtensionLifecycle {
                        override fun start(context: Context, cause: WatchCause) {
                            if (cause == WatchCause.PROCESS_START) {
                                thread(name = "activities-assistant-restore") { Activities.restorePending() }
                            }
                        }
                    }
            )
            ShizukuStateMachine.addListener { state ->
                when (state) {
                    ShizukuStateMachine.State.RUNNING -> {
                        if (serverStartDispatched.compareAndSet(false, true)) {
                            val uid = runCatching { Shizuku.requireServer().uid }.getOrDefault(-1)
                            thread(name = "kiri-ext-server-start") { onServerStarted(app, uid) }
                        }
                    }
                    ShizukuStateMachine.State.STOPPED,
                    ShizukuStateMachine.State.CRASHED -> serverStartDispatched.set(false)
                    ShizukuStateMachine.State.STARTING,
                    ShizukuStateMachine.State.STOPPING -> Unit
                }
            }
            if (ShizukuStateMachine.isRunning() && serverStartDispatched.compareAndSet(false, true)) {
                val uid = runCatching { Shizuku.requireServer().uid }.getOrDefault(-1)
                thread(name = "kiri-ext-server-start") { onServerStarted(app, uid) }
            }
            builtInsInitialized = true
        }
    }

    fun registerSwitch(id: String, labSwitch: LabSwitch) {
        synchronized(this) {
            switchRegistry[id] = labSwitch
        }
    }

    fun switchFor(id: String): LabSwitch? = synchronized(this) { switchRegistry[id] }

    fun permissions(context: Context = ShizukuApplication.appContext): ExtensionPermissions =
        permissionsRef
            ?: synchronized(this) {
                permissionsRef ?: ExtensionPermissions(context.applicationContext).also { permissionsRef = it }
            }

    fun registerForegroundHold(extensionId: ExtensionId, hold: ForegroundHold) {
        synchronized(this) { foregroundHoldRegistry.add(extensionId to hold) }
    }

    fun foregroundHolds(): List<ForegroundHold> {
        val extStore = store()
        return synchronized(this) { foregroundHoldRegistry.toList() }
            .filter { (id, _) -> extStore.isEnabled(id) }
            .map { (_, hold) -> hold }
    }

    fun registerBackup(backup: SliceBackup) {
        synchronized(this) { backupRegistry.add(backup) }
    }

    fun backups(): List<SliceBackup> = synchronized(this) { backupRegistry.toList() }

    fun registerLifecycle(extensionId: ExtensionId, hook: ExtensionLifecycle) {
        synchronized(this) { lifecycleRegistry.add(extensionId to hook) }
    }

    fun wantsTheUnlock(): Boolean {
        val extStore = store()
        return synchronized(this) { lifecycleRegistry.toList() }
            .any { (id, hook) -> extStore.isEnabled(id) && hook.wantsTheUnlock() }
    }

    fun startAll(context: Context, cause: WatchCause) {
        val extStore = store(context)
        val hooks = synchronized(this) { lifecycleRegistry.toList() }
        hooks.forEach { (id, hook) -> if (extStore.isEnabled(id)) hook.start(context, cause) }
    }

    fun isExtensionEnabled(id: String): Boolean = isExtensionEnabled(ShizukuApplication.appContext, id)

    fun isExtensionEnabled(context: Context, id: String): Boolean =
        ExtensionId.parse(id)?.let { store(context).isEnabled(it) } ?: false

    fun setExtensionEnabled(context: Context, extension: InstalledExtension, enabled: Boolean) {
        val appContext = context.applicationContext
        val extStore = store(appContext)
        val id = extension.manifest.id
        extStore.setEnabled(id, enabled)
        if (!enabled) {
            val session = synchronized(this) { activeSessions.remove(id) }
            session?.close()
        }
        when (id.value) {
            "firewall" -> {
                val _ = runCatching {
                    BlockedGates.set("FIREWALL", enabled, FirewallList::readFirewallBlockedInstalled) { app, block ->
                        AppFirewall.setNetworkBlocked(appContext, app, block)
                    }
                }
            }
            "autostart" -> {
                val _ = runCatching { AutoStartGate.setOn(enabled) }
            }
            "forcedark" -> {
                ForceDark.setEnabled(enabled)
                if (!enabled) {
                    val _ = runCatching { ForceDarkHold.restoreAlways() }
                }
                HidingWatchService.refresh(appContext)
            }
            "rotation" -> {
                val _ = runCatching { RotationOverride.setEnabled(enabled) }
                if (!enabled) {
                    val _ = runCatching { RotationLock.restore() }
                }
                HidingWatchService.refresh(appContext)
            }
            "ringerlock" -> RingerLock.setEnabled(appContext, enabled)
            "accessibility" -> {
                AccessibilityKeepAlive.setEnabled(appContext, enabled)
                AccessibilityKeepAliveService.refresh(appContext)
            }
        }
        if (enabled && extension.manifest.hooks.onServerStart && ShizukuStateMachine.isRunning()) {
            val live = extension.copy(enabled = true)
            val uid = runCatching { Shizuku.requireServer().uid }.getOrDefault(-1)
            val payload = serverStartPayload(uid)
            thread(name = "kiri-ext-server-start-${id.value}") {
                val _ = runCatching { callHook(live, "on_server_start", payload, appContext) }
            }
        }
    }

    fun setExtensionHidden(context: Context, extension: InstalledExtension, hidden: Boolean) {
        val extStore = store(context)
        if (hidden) {
            setExtensionEnabled(context, extension, false)
        }
        extStore.setHidden(extension.manifest.id, hidden)
    }

    /**
     * Removes an extension from active use: stops/unloads it, disables its gate/services, revokes runtime permissions,
     * and clears its private prefs. Custom extensions are removed from disk; built-in APK assets are marked hidden so
     * zero Lua loads until re-added from the Available filter in Manage extensions.
     */
    fun removeExtension(context: Context, extension: InstalledExtension) {
        val appContext = context.applicationContext
        val id = extension.manifest.id
        setExtensionEnabled(appContext, extension, false)
        permissions(appContext).revokeAll(id)
        ExtensionPrefs.clearData(appContext, id)
        appContext.getSharedPreferences("lua_ext_${id.value}", Context.MODE_PRIVATE).edit { clear() }
        val extStore = store(appContext)
        if (!extension.builtIn) {
            val _ = extStore.uninstall(id)
        }
        // Always mark hidden if a bundled copy exists so it moves to Available instead of silently reappearing.
        if (extStore.listBuiltIn().any { it.manifest.id == id }) {
            extStore.setHidden(id, true)
        }
        // Last, as Android may ask the user: one they keep says that its extension is gone.
        val _ = runBlocking { ExtensionApps.remove(appContext, id) }
    }

    /** Adds an optional or previously removed built-in extension back to Extensions and enables it. */
    fun addBuiltIn(context: Context, extension: InstalledExtension) {
        val appContext = context.applicationContext
        store(appContext).setHidden(extension.manifest.id, false)
        setExtensionEnabled(appContext, extension, true)
    }

    fun store(context: Context = ShizukuApplication.appContext): ExtensionStore =
        storeRef
            ?: synchronized(this) {
                storeRef
                    ?: context.applicationContext
                        .let { app -> ExtensionStore(app, extensionLogger, languages = { userLanguageTags(app) }) }
                        .also { storeRef = it }
            }

    fun registry(context: Context = ShizukuApplication.appContext): CapabilityRegistry =
        registryRef
            ?: synchronized(this) {
                registryRef
                    ?: CapabilityRegistry(
                            AppCoreFunctions(context.applicationContext),
                            publicApi(context.applicationContext),
                        )
                        .also { registryRef = it }
            }

    fun runner(context: Context = ShizukuApplication.appContext): ExtensionHeadlessRunner =
        runnerRef
            ?: synchronized(this) {
                runnerRef
                    ?: ExtensionHeadlessRunner(
                            preludeSource = store(context).preludeSource(),
                            capabilities = registry(context),
                            permissions = permissions(context),
                            logger = extensionLogger,
                        )
                        .also { runnerRef = it }
            }

    private fun serverStartPayload(uid: Int): LuaValue =
        LuaValue.map(
            "uid" to LuaValue.of(uid),
            "sdk" to LuaValue.of(Build.VERSION.SDK_INT),
        )

    fun onServerStarted(context: Context = ShizukuApplication.appContext, uid: Int) {
        val extStore = store(context)
        thread(name = "kiri-ext-apps") {
            runBlocking { ExtensionApps.tidy(context, extStore.listEffective().map { it.manifest }) }
        }
        val payload = serverStartPayload(uid)
        extStore.listEffective().forEach { ext ->
            if (!ext.enabled || ext.hidden || !ext.manifest.hooks.onServerStart) return@forEach
            val _ = runCatching { callHook(ext, "on_server_start", payload, context) }
        }
    }

    fun listToolboxItems(context: Context = ShizukuApplication.appContext): List<ExtensionToolboxItem> =
        store(context).listEffective().filter { !it.hidden }.map(::ExtensionToolboxItem)

    fun listAllToolboxItems(context: Context = ShizukuApplication.appContext): List<ExtensionToolboxItem> =
        store(context).listEffective().map(::ExtensionToolboxItem)

    fun find(id: ExtensionId, context: Context = ShizukuApplication.appContext): InstalledExtension? =
        store(context).listEffective().firstOrNull { it.manifest.id == id }

    fun findByRoute(route: String, context: Context = ShizukuApplication.appContext): ExtensionToolboxItem? =
        listAllToolboxItems(context).firstOrNull { it.route == route }

    fun createSession(
        extension: InstalledExtension,
        context: Context = ShizukuApplication.appContext,
    ): ExtensionSession {
        val extStore = store(context)
        check(extension.enabled && extStore.isEnabled(extension.manifest.id)) {
            "extension '${extension.manifest.id.value}' is disabled and unloaded"
        }
        val session =
            ExtensionSession(
                manifest = extension.manifest,
                preludeSource = extStore.preludeSource(),
                entrySource = extStore.readEntrySource(extension),
                moduleLoader = { mod -> extStore.readModuleSource(extension, mod) },
                capabilities = registry(context),
                permissions = permissions(context),
                logger = extensionLogger,
            )
        synchronized(this) { activeSessions[extension.manifest.id] = session }
        return session
    }

    fun onSessionClosed(id: ExtensionId, session: ExtensionSession) {
        synchronized(this) {
            if (activeSessions[id] === session) activeSessions.remove(id)
        }
    }

    fun callHookById(
        id: ExtensionId,
        hookName: String,
        arg: LuaValue = LuaValue.Nil,
        context: Context = ShizukuApplication.appContext,
    ): LuaResult<LuaValue> {
        val extStore = store(context)
        if (!extStore.isEnabled(id)) {
            return LuaResult.Err(LuaError.RuntimeError("extension '${id.value}' is disabled"))
        }
        val extension =
            extStore.listEffective().firstOrNull { it.manifest.id == id }
                ?: return LuaResult.Err(LuaError.RuntimeError("extension '${id.value}' not found"))
        return callHook(extension, hookName, arg, context)
    }

    fun callHook(
        extension: InstalledExtension,
        hookName: String,
        arg: LuaValue = LuaValue.Nil,
        context: Context = ShizukuApplication.appContext,
    ): LuaResult<LuaValue> {
        val extStore = store(context)
        if (!extension.enabled || !extStore.isEnabled(extension.manifest.id)) {
            return LuaResult.Err(LuaError.RuntimeError("extension '${extension.manifest.id.value}' is disabled"))
        }
        return runner(context)
            .callHook(
                manifest = extension.manifest,
                entrySource = extStore.readEntrySource(extension),
                hookName = hookName,
                arg = arg,
                moduleLoader = { mod -> extStore.readModuleSource(extension, mod) },
            )
    }
}

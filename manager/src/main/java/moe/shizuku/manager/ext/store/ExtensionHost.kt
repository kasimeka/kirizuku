package moe.shizuku.manager.ext.store

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.accesslog.AccessLogService
import moe.shizuku.manager.accesslog.AccessLoggers
import moe.shizuku.manager.ext.api.publicApi
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.ext.auth.Confirmations
import moe.shizuku.manager.ext.cap.AppCoreFunctions
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.ExtensionPrefs
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.cap.userLanguageTags
import moe.shizuku.manager.ext.foreground.ForegroundListeners
import moe.shizuku.manager.ext.foreground.ForegroundService
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.notifications.ExtensionNotifications
import moe.shizuku.manager.ext.review.ExtensionReviews
import moe.shizuku.manager.ext.runtime.Allowance
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionLogContext
import moe.shizuku.manager.ext.runtime.ExtensionLogEvent
import moe.shizuku.manager.ext.runtime.ExtensionLogger
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.server.ServerEvents
import moe.shizuku.manager.ext.settings.ExtensionSettings
import moe.shizuku.manager.ext.settings.SettingWatchers
import moe.shizuku.manager.ext.settings.SettingsWatchService
import moe.shizuku.manager.ext.shortcuts.Shortcuts
import moe.shizuku.manager.ext.ui.applist.forgetAppLists
import moe.shizuku.manager.ext.vm.LuaError
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ktx.isUserUnlockedCompat
import moe.shizuku.manager.lockdown.LockdownService
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.ExtensionWhat
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.WatchCause
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.manage.NetworkHold
import moe.shizuku.manager.manage.PowerControl
import moe.shizuku.manager.profiles.ConnectedApps
import moe.shizuku.manager.profiles.ProfileCrossings
import moe.shizuku.manager.start.StartConfigPolicy.ServerKind
import moe.shizuku.manager.start.liveServerKind
import moe.shizuku.manager.toolbox.ForegroundHold
import moe.shizuku.manager.toolbox.WatchNotice
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAliveService
import moe.shizuku.manager.toolbox.activities.Activities
import moe.shizuku.manager.toolbox.autostart.AutoStartGate
import moe.shizuku.manager.toolbox.autostart.settleAutoStart
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold
import moe.shizuku.manager.toolbox.ringerlock.RingerLock
import moe.shizuku.manager.toolbox.ringerlock.RingerLockService
import moe.shizuku.manager.trial.Trials
import moe.shizuku.manager.utils.ShizukuStateMachine

internal fun ServerKind.permissionLevel(): PermissionLevel =
    if (this == ROOT) PermissionLevel.ROOT else PermissionLevel.ADB

interface ExtensionLifecycle {
    fun start(context: Context, cause: WatchCause)
}

/** The processor time that the hooks of one extension may use, one at a time. */
private class HookShare {
    val turn = Mutex()
    val work = Allowance.ofWork()
}

/** Single host facade for loading, executing, and managing Lua extensions across UI, tiles, and widgets. */
object ExtensionHost {
    private val switchRegistry = mutableMapOf<String, LabSwitch>()
    private val foregroundHoldRegistry = mutableListOf<Pair<ExtensionId, ForegroundHold>>()
    private val restoredRegistry = mutableListOf<(Context) -> Unit>()
    private val lifecycleRegistry = mutableListOf<Pair<ExtensionId, ExtensionLifecycle>>()
    private val openSessions = OpenSessions<ExtensionSession>()
    private val hookShares = ConcurrentHashMap<ExtensionId, HookShare>()
    private val extensionLogger = ExtensionLogger { event, id, ctx ->
        val what =
            when (event) {
                ExtensionLogEvent.LOADED -> ExtensionWhat.LOADED
                ExtensionLogEvent.UNLOADED -> ExtensionWhat.UNLOADED
                ExtensionLogEvent.LOAD_FAILED -> ExtensionWhat.LOAD_FAILED
                ExtensionLogEvent.RUNTIME_ERROR -> ExtensionWhat.RUNTIME_ERROR
                ExtensionLogEvent.BUDGET_EXCEEDED -> ExtensionWhat.BUDGET_EXCEEDED
                ExtensionLogEvent.SLOWED -> ExtensionWhat.SLOWED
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
    @Volatile private var storeRef: ExtensionStore? = null
    @Volatile private var permissionsRef: ExtensionPermissions? = null
    @Volatile private var registryRef: CapabilityRegistry? = null
    @Volatile private var runnerRef: ExtensionHeadlessRunner? = null

    /** Nothing before the first unlock, as extensions are in storage that is encrypted until then. */
    fun initBuiltIns(context: Context) {
        if (builtInsInitialized || !context.isUserUnlockedCompat()) return
        synchronized(this) {
            if (builtInsInitialized) return
            val app = context.applicationContext
            AppManager.carryOver(app)
            val effective = store(app).listEffective().associateBy { it.manifest.id.value }
            effective["autostart"]?.let { ext ->
                switchRegistry["autostart"] =
                    ExtensionLabSwitch(ext.manifest.id, ext.manifest.icon, R.string.tab_autostart)
            }
            restoredRegistry.add(AppManager::carryOver)
            restoredRegistry.add(RingerLockService::refresh)
            restoredRegistry.add(AccessibilityKeepAliveService::refresh)
            restoredRegistry.add(Shortcuts::refresh)
            restoredRegistry.add(ForegroundService::refresh)
            restoredRegistry.add(SettingsWatchService::refresh)
            restoredRegistry.add(LockdownService::refresh)
            restoredRegistry.add(AccessLogService::refresh)
            foregroundHoldRegistry.add(
                AppManager.ID to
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
                        override fun start(context: Context, cause: WatchCause) =
                            RingerLockService.startIfEnabled(context, cause)
                    }
            )
            lifecycleRegistry.add(
                requireNotNull(ExtensionId.parse("activities")) to
                    object : ExtensionLifecycle {
                        override fun start(context: Context, cause: WatchCause) {
                            if (cause != WatchCause.BOOT_COMPLETED) {
                                thread(name = "activities-assistant-restore") { Activities.restorePending() }
                            }
                        }
                    }
            )
            ShizukuStateMachine.addListener { state ->
                if (state == ShizukuStateMachine.State.RUNNING) {
                    thread(name = "kiri-ext-server-start") { onServerStarted(app) }
                }
            }
            ServerEvents.start(app)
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
                permissionsRef
                    ?: ExtensionPermissions(context.applicationContext) { liveServerKind().permissionLevel() }
                        .also { created ->
                            created.onChange {
                                thread(name = "kiri-ext-permissions") { refreshListening(context.applicationContext) }
                            }
                            permissionsRef = created
                        }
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

    /** Before a restore: a running extension would go on with the code and the settings that are being replaced. */
    fun closeSessions() = openSessions.closeAll()

    /** After an install or an update: nothing goes on with the code or the manifest of the version before it. */
    fun installed(context: Context, id: ExtensionId) {
        openSessions.close(id)
        refreshListening(context)
        ServerEvents.turnedOn(id)
    }

    /** After a restore: puts the services of the extensions back in step with their settings. */
    fun restored(context: Context) = synchronized(this) { restoredRegistry.toList() }.forEach { it(context) }

    fun registerLifecycle(extensionId: ExtensionId, hook: ExtensionLifecycle) {
        synchronized(this) { lifecycleRegistry.add(extensionId to hook) }
    }

    fun startAll(context: Context, cause: WatchCause) {
        if (!context.isUserUnlockedCompat()) return
        val extStore = store(context)
        val hooks = synchronized(this) { lifecycleRegistry.toList() }
        hooks.forEach { (id, hook) -> if (extStore.isEnabled(id)) hook.start(context, cause) }
        refreshListening(context)
    }

    /** What listens for extensions, each only for those that the user allows the server that runs now. */
    private fun refreshListening(context: Context) {
        Shortcuts.refresh(context)
        ForegroundService.refresh(context)
        SettingsWatchService.refresh(context)
        AccessibilityKeepAliveService.refresh(context)
        NetworkHold.refresh(context)
        ProfileCrossings.refresh(context)
        ConnectedApps.refresh(context)
        LockdownService.refresh(context)
        AccessLogService.refresh(context)
        ExtensionNotifications.refresh(context, store(context).listEffective())
        // A server that died could not, and its extension may be gone since.
        thread(name = "kiri-ext-limits") {
            endUnownedLimits(store(context))
            Trials.refresh(context)
        }
    }

    fun isExtensionEnabled(id: String): Boolean = isExtensionEnabled(ShizukuApplication.appContext, id)

    fun isExtensionEnabled(context: Context, id: String): Boolean =
        ExtensionId.parse(id)?.let { store(context).isEnabled(it) } ?: false

    fun setExtensionEnabled(context: Context, extension: InstalledExtension, enabled: Boolean) {
        val appContext = context.applicationContext
        val extStore = store(appContext)
        val id = extension.manifest.id
        extStore.setEnabled(id, enabled)
        if (!enabled) openSessions.close(id)
        when (id.value) {
            "autostart" -> {
                val _ = runCatching { AutoStartGate.setOn(enabled) }
            }
            AppManager.ID.value -> AppManager.switched(appContext, enabled)
            "ringerlock" -> RingerLock.setEnabled(appContext, enabled)
        }
        if (extension.manifest.hooks.onShortcut) Shortcuts.refresh(appContext)
        if (extension.manifest.hooks.onAppChanged) ForegroundService.refresh(appContext)
        if (extension.manifest.hooks.onSettingChanged) SettingsWatchService.refresh(appContext)
        if (Capability.ACCESS_LOG in extension.manifest.capabilities) AccessLogService.refresh(appContext)
        ExtensionNotifications.switched(appContext, extension.manifest, enabled)
        AccessibilityKeepAlive.extensionSwitched(appContext, id, enabled)
        if (enabled) {
            ServerEvents.turnedOn(id)
        } else {
            ServerEvents.turnedOff(id)
            ExtensionReviews.cancel(id)
            Confirmations.cancel(id)
            ExtensionSettings.forget(id)
            ExtensionSettings.release(id)
            NetworkHold.unset(appContext, id)
            ProfileCrossings.unset(id)
            ConnectedApps.unset(id)
            thread(name = "kiri-ext-undo") {
                Trials.unset(appContext, id)
                ExtensionSettings.putBack()
                endUnownedLimits(extStore)
            }
        }
    }

    /** The limits are the phone's, not one extension's: they go with the last that can set them. Blocking. */
    private fun endUnownedLimits(extStore: ExtensionStore) {
        val isOwned =
            extStore.listEffective().any {
                Capability.POWER_CONTROL in it.manifest.capabilities && extStore.isEnabled(it.manifest.id)
            }
        if (!isOwned) PowerControl.restoreUnderRoot()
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
        Shortcuts.clear(appContext, id)
        ForegroundListeners.clear(appContext, id)
        SettingWatchers.clear(appContext, id)
        AccessLoggers.forget(appContext, id)
        AccessibilityKeepAlive.clear(appContext, id)
        forgetAppLists(id)
        ExtensionNotifications.remove(appContext, id.value)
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

    private fun onServerStarted(context: Context) {
        val extStore = store(context)
        thread(name = "kiri-ext-apps") {
            settleAutoStart(extStore)
            runBlocking {
                extStore
                    .listEffective()
                    .firstOrNull { it.manifest.id == AppManager.ID && it.enabled }
                    ?.let { ExtensionApps.replace(context, AppManager.INSTALLER, it.manifest) }
                ExtensionApps.tidy(context, extStore.listEffective().map { it.manifest })
            }
        }
        refreshListening(context)
        ExtensionSettings.putBack()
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
        // One that waits to be introduced is off, and has no permission that its page could use.
        val id = extension.manifest.id
        val isBundled = extStore.listBuiltIn().any { it.manifest.id == id }
        val isOnlyLookedAt = isBundled && !extStore.hasChoice(id)
        check(isOnlyLookedAt || extension.enabled && extStore.isEnabled(extension.manifest.id)) {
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
        openSessions.add(extension.manifest.id, session)
        return session
    }

    fun onSessionClosed(id: ExtensionId, session: ExtensionSession) {
        if (openSessions.remove(id, session)) {
            ExtensionReviews.cancel(id)
            Confirmations.cancel(id)
        }
    }

    fun callHookById(
        id: ExtensionId,
        hookName: String,
        arg: LuaValue = LuaValue.Nil,
        context: Context = ShizukuApplication.appContext,
        onHostCall: () -> Unit = {},
    ): LuaResult<LuaValue> {
        val extStore = store(context)
        if (!extStore.isEnabled(id)) {
            return LuaResult.Err(LuaError.RuntimeError("extension '${id.value}' is disabled"))
        }
        val extension =
            extStore.listEffective().firstOrNull { it.manifest.id == id }
                ?: return LuaResult.Err(LuaError.RuntimeError("extension '${id.value}' not found"))
        return callHook(extension, hookName, arg, context, onHostCall)
    }

    /**
     * A hook for something that happened, which the hook may cause again by itself. So that it cannot keep the phone
     * busy, it waits here once the extension has used up its share.
     */
    suspend fun tell(id: ExtensionId, hookName: String, arg: LuaValue, context: Context) {
        val share = hookShares.computeIfAbsent(id) { HookShare() }
        share.turn.withLock {
            delay(share.work.wait(SystemClock.elapsedRealtime().milliseconds))
            val startedAt = SystemClock.currentThreadTimeMillis().milliseconds
            var hostCalls = 0
            // Its files can be gone, as while it is being replaced.
            runCatching { callHookById(id, hookName, arg, context) { hostCalls += 1 } }
                .onFailure {
                    extensionLogger.log(
                        ExtensionLogEvent.LOAD_FAILED,
                        id.value,
                        ExtensionLogContext(detail = ErrorClass.of(it).value, hook = hookName),
                    )
                }
            val worked = SystemClock.currentThreadTimeMillis().milliseconds - startedAt
            share.work.take(SystemClock.elapsedRealtime().milliseconds, Allowance.hookWork(worked, hostCalls))
            ExtensionNews.tell(id)
        }
    }

    fun callHook(
        extension: InstalledExtension,
        hookName: String,
        arg: LuaValue = LuaValue.Nil,
        context: Context = ShizukuApplication.appContext,
        onHostCall: () -> Unit = {},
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
                onHostCall = onHostCall,
            )
    }
}

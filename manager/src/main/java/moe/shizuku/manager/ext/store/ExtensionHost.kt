package moe.shizuku.manager.ext.store

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.cap.AccessibilityCapability
import moe.shizuku.manager.ext.cap.ActivitiesCapability
import moe.shizuku.manager.ext.cap.AppOpsCapability
import moe.shizuku.manager.ext.cap.AppsReadCapability
import moe.shizuku.manager.ext.cap.CapabilityProvider
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreCapability
import moe.shizuku.manager.ext.cap.DeviceInfoCapability
import moe.shizuku.manager.ext.cap.DisplayCapability
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.ExtensionStrings
import moe.shizuku.manager.ext.cap.FilesCapability
import moe.shizuku.manager.ext.cap.FilesReadCapability
import moe.shizuku.manager.ext.cap.FilesWriteCapability
import moe.shizuku.manager.ext.cap.FirewallCapability
import moe.shizuku.manager.ext.cap.ForceDarkCapability
import moe.shizuku.manager.ext.cap.InstallerCapability
import moe.shizuku.manager.ext.cap.LogcatCapability
import moe.shizuku.manager.ext.cap.MergeSplitsCapability
import moe.shizuku.manager.ext.cap.MonetCapability
import moe.shizuku.manager.ext.cap.PinsCapability
import moe.shizuku.manager.ext.cap.PowerCapability
import moe.shizuku.manager.ext.cap.PowerThermalCapability
import moe.shizuku.manager.ext.cap.PrefsCapability
import moe.shizuku.manager.ext.cap.QuickTilesCapability
import moe.shizuku.manager.ext.cap.RingerLockCapability
import moe.shizuku.manager.ext.cap.RotationCapability
import moe.shizuku.manager.ext.cap.ShellCapability
import moe.shizuku.manager.ext.cap.WifiCapability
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
import moe.shizuku.manager.R
import rikka.shizuku.Shizuku

interface ExtensionLifecycle {
    fun wantsTheUnlock(): Boolean = false

    fun start(context: Context, cause: WatchCause) = Unit
}

/** Single host facade for loading, executing, and managing Lua extensions across UI, tiles, and widgets. */
object ExtensionHost {
    private val extraProviders = mutableListOf<CapabilityProvider>()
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
            extraProviders.add(PowerCapability())
            extraProviders.add(QuickTilesCapability(app))
            extraProviders.add(DisplayCapability())
            extraProviders.add(AppsReadCapability(app))
            extraProviders.add(FirewallCapability(app))
            extraProviders.add(AppOpsCapability())
            extraProviders.add(RingerLockCapability(app))
            extraProviders.add(ForceDarkCapability(app))
            extraProviders.add(RotationCapability(app))
            extraProviders.add(DeviceInfoCapability())
            extraProviders.add(PowerThermalCapability())
            extraProviders.add(AccessibilityCapability(app))
            extraProviders.add(MonetCapability(app))
            extraProviders.add(MergeSplitsCapability(app))
            extraProviders.add(WifiCapability(app))
            extraProviders.add(ActivitiesCapability(app))
            extraProviders.add(LogcatCapability(app))
            extraProviders.add(FilesCapability(app))
            extraProviders.add(FilesReadCapability(app))
            extraProviders.add(FilesWriteCapability())
            extraProviders.add(InstallerCapability(app))
            extraProviders.add(ShellCapability(app))
            registerWave2Strings()
            registerWave3Strings()
            registerWave4Strings()
            registryRef = null
            runnerRef = null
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
            backupRegistry.add(
                SliceBackup(excludedKeys = setOf("force_dark_applied", "force_dark_saved_night_mode"))
            )
            backupRegistry.add(
                SliceBackup(
                    files = listOf(BackupFile("accessibility", AccessibilityKeepAlive.FILE, WhenAbsent.CLEAR)),
                    afterRestore = AccessibilityKeepAliveService::refresh,
                )
            )
            backupRegistry.add(
                SliceBackup(excludedKeys = setOf("activities_assistant_backup"))
            )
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

    fun registerProvider(provider: CapabilityProvider) {
        synchronized(this) {
            extraProviders.add(provider)
            registryRef = null
            runnerRef = null
        }
    }

    fun registerSwitch(id: String, labSwitch: LabSwitch) {
        synchronized(this) {
            switchRegistry[id] = labSwitch
        }
    }

    fun switchFor(id: String): LabSwitch? = synchronized(this) { switchRegistry[id] }

    fun permissions(context: Context = ShizukuApplication.appContext): ExtensionPermissions =
        permissionsRef ?: synchronized(this) {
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
        extStore.cacheManifest(extension.manifest)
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
        extStore.cacheManifest(extension.manifest)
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
        PrefsCapability.clearData(appContext, id)
        appContext.getSharedPreferences("lua_ext_${id.value}", Context.MODE_PRIVATE).edit { clear() }
        val extStore = store(appContext)
        if (!extension.builtIn) {
            val _ = extStore.uninstall(id)
        }
        // Always mark hidden if a bundled copy exists so it moves to Available instead of silently reappearing.
        if (extStore.listBuiltIn().any { it.manifest.id == id }) {
            extStore.setHidden(id, true)
        }
    }

    /** Adds an optional or previously removed built-in extension back to Extensions and enables it. */
    fun addBuiltIn(context: Context, extension: InstalledExtension) {
        val appContext = context.applicationContext
        store(appContext).setHidden(extension.manifest.id, false)
        setExtensionEnabled(appContext, extension, true)
    }

    fun store(context: Context = ShizukuApplication.appContext): ExtensionStore =
        storeRef ?: synchronized(this) {
            storeRef ?: ExtensionStore(context.applicationContext, extensionLogger).also { storeRef = it }
        }

    fun registry(context: Context = ShizukuApplication.appContext): CapabilityRegistry =
        registryRef ?: synchronized(this) {
            registryRef
                ?: CapabilityRegistry(
                    buildList {
                        add(CoreCapability(context.applicationContext))
                        add(PrefsCapability(context.applicationContext))
                        add(PinsCapability())
                        addAll(extraProviders)
                    }
                ).also { registryRef = it }
        }

    fun runner(context: Context = ShizukuApplication.appContext): ExtensionHeadlessRunner =
        runnerRef ?: synchronized(this) {
            runnerRef
                ?: ExtensionHeadlessRunner(
                    preludeSource = store(context).preludeSource(),
                    capabilities = registry(context),
                    permissions = permissions(context),
                    logger = extensionLogger,
                ).also { runnerRef = it }
        }

    private fun serverStartPayload(uid: Int): LuaValue =
        LuaValue.map(
            "uid" to LuaValue.of(uid),
            "sdk" to LuaValue.of(Build.VERSION.SDK_INT),
        )

    fun onServerStarted(context: Context = ShizukuApplication.appContext, uid: Int) {
        val extStore = store(context)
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
        return runner(context).callHook(
            manifest = extension.manifest,
            entrySource = extStore.readEntrySource(extension),
            hookName = hookName,
            arg = arg,
            moduleLoader = { mod -> extStore.readModuleSource(extension, mod) },
        )
    }

    private fun registerWave2Strings() {
        ExtensionStrings.registerAll(
            mapOf(
                "tab_autostart" to R.string.tab_autostart,
                "sound_lock" to R.string.sound_lock,
                "ringer_lock_summary" to R.string.ringer_lock_summary,
                "ringer_lock_switch" to R.string.ringer_lock_switch,
                "ringer_lock_on_summary" to R.string.ringer_lock_on_summary,
                "ringer_lock_off_summary" to R.string.ringer_lock_off_summary,
                "ringer_lock_requirements" to R.string.ringer_lock_requirements,
                "ringer_lock_notification_title" to R.string.ringer_lock_notification_title,
                "ringer_lock_notification_text" to R.string.ringer_lock_notification_text,
                "ringer_lock_notification_watching" to R.string.ringer_lock_notification_watching,
                "ringer_lock_mode_normal" to R.string.ringer_lock_mode_normal,
                "ringer_lock_mode_silent" to R.string.ringer_lock_mode_silent,
                "tab_force_dark" to R.string.tab_force_dark,
                "force_dark_gate_disabled" to R.string.force_dark_gate_disabled,
                "force_dark_count" to R.string.force_dark_count,
                "force_dark_filter_forced" to R.string.force_dark_filter_forced,
                "force_dark_filter_not" to R.string.force_dark_filter_not,
                "force_dark_empty" to R.string.force_dark_empty,
                "force_dark_toggled" to R.string.force_dark_toggled,
                "rotation_count" to R.string.rotation_count,
                "rotation_gate_off" to R.string.rotation_gate_off,
                "rotation_note" to R.string.rotation_note,
                "rotation_empty" to R.string.rotation_empty,
                "rotation_needs_shizuku" to R.string.rotation_needs_shizuku,
                "tab_device_info" to R.string.tab_device_info,
                "device_status" to R.string.device_status,
                "temperature" to R.string.temperature,
                "device_voltage" to R.string.device_voltage,
                "device_current_average" to R.string.device_current_average,
                "device_charge_counter" to R.string.device_charge_counter,
                "device_technology" to R.string.device_technology,
                "health" to R.string.health,
                "device_charged" to R.string.device_charged,
                "device_bsoh" to R.string.device_bsoh,
                "device_cycles" to R.string.device_cycles,
                "device_asoc" to R.string.device_asoc,
                "device_first_use" to R.string.device_first_use,
                "device_max_temp" to R.string.device_max_temp,
                "device_max_current" to R.string.device_max_current,
                "device_health_source" to R.string.device_health_source,
                "device_usage" to R.string.device_usage,
                "device_screen_on" to R.string.device_screen_on,
                "device_time_on_battery" to R.string.device_time_on_battery,
                "device_screen_off" to R.string.device_screen_off,
                "device_doze" to R.string.device_doze,
                "device_usage_note" to R.string.device_usage_note,
                "device_drain" to R.string.device_drain,
                "device_drain_note" to R.string.device_drain_note,
                "device_max_charging_current" to R.string.device_max_charging_current,
                "device_max_charging_voltage" to R.string.device_max_charging_voltage,
                "device_capacity_rated" to R.string.device_capacity_rated,
                "device_capacity_typical" to R.string.device_capacity_typical,
                "device_capacity" to R.string.device_capacity,
                "device_capacity_estimated" to R.string.device_capacity_estimated,
                "device_capacity_learned" to R.string.device_capacity_learned,
                "device_capacity_range" to R.string.device_capacity_range,
                "device_capacity_note" to R.string.device_capacity_note,
                "device_history_level" to R.string.device_history_level,
                "device_model" to R.string.device_model,
                "device_kernel" to R.string.device_kernel,
                "device_abi" to R.string.device_abi,
                "device_cores" to R.string.device_cores,
                "device_uptime" to R.string.device_uptime,
                "device_memory" to R.string.device_memory,
                "device_server" to R.string.device_server,
                "device_start_method" to R.string.device_start_method,
                "device_app_in_front" to R.string.device_app_in_front,
                "device_hiding_held" to R.string.device_hiding_held,
                "device_thermal" to R.string.device_thermal,
                "device_thermal_note" to R.string.device_thermal_note,
                "device_load_average" to R.string.device_load_average,
                "device_cpu_note" to R.string.device_cpu_note,
                "power_thermal_title" to R.string.power_thermal_title,
                "power_thermal_description" to R.string.power_thermal_description,
                "power_read_failed" to R.string.power_read_failed,
                "power_mode_title" to R.string.power_mode_title,
                "power_mode_saver" to R.string.power_mode_saver,
                "power_mode_saver_summary" to R.string.power_mode_saver_summary,
                "power_mode_balanced" to R.string.power_mode_balanced,
                "power_mode_balanced_summary" to R.string.power_mode_balanced_summary,
                "power_mode_performance" to R.string.power_mode_performance,
                "power_mode_performance_summary" to R.string.power_mode_performance_summary,
                "power_mode_fixed" to R.string.power_mode_fixed,
                "power_mode_fixed_summary" to R.string.power_mode_fixed_summary,
                "power_mode_applied" to R.string.power_mode_applied,
                "power_mode_not_confirmed" to R.string.power_mode_not_confirmed,
                "power_mode_unreadable" to R.string.power_mode_unreadable,
                "power_throttle_none" to R.string.power_throttle_none,
                "power_throttle_none_detail" to R.string.power_throttle_none_detail,
                "power_throttle_mi_thermald" to R.string.power_throttle_mi_thermald,
                "power_throttle_mi_thermald_detail" to R.string.power_throttle_mi_thermald_detail,
                "power_throttle_hal" to R.string.power_throttle_hal,
                "power_throttle_hal_detail" to R.string.power_throttle_hal_detail,
                "power_throttle_hal_detail_cap" to R.string.power_throttle_hal_detail_cap,
                "power_board_temp" to R.string.power_board_temp,
                "power_thermal_status" to R.string.power_thermal_status,
                "power_sconfig" to R.string.power_sconfig,
                "power_privilege" to R.string.power_privilege,
                "power_privilege_root" to R.string.power_privilege_root,
                "power_privilege_shell" to R.string.power_privilege_shell,
                "power_clusters" to R.string.power_clusters,
                "power_clusters_none" to R.string.power_clusters_none,
                "power_cluster_little" to R.string.power_cluster_little,
                "power_cluster_big" to R.string.power_cluster_big,
                "power_cluster_prime" to R.string.power_cluster_prime,
                "power_cluster_numbered" to R.string.power_cluster_numbered,
                "power_cluster_freq" to R.string.power_cluster_freq,
                "power_sconfig_title" to R.string.power_sconfig_title,
                "power_sconfig_read_only" to R.string.power_sconfig_read_only,
                "power_sconfig_applied" to R.string.power_sconfig_applied,
                "power_sconfig_not_confirmed" to R.string.power_sconfig_not_confirmed,
                "power_sconfig_failed" to R.string.power_sconfig_failed,
            )
        )
    }

    private fun registerWave3Strings() {
        ExtensionStrings.registerAll(
            mapOf(
                "tab_accessibility" to R.string.tab_accessibility,
                "accessibility_boot_summary" to R.string.accessibility_boot_summary,
                "accessibility_empty" to R.string.accessibility_empty,
                "accessibility_gate_off" to R.string.accessibility_gate_off,
                "accessibility_count" to R.string.accessibility_count,
                "accessibility_no_match" to R.string.accessibility_no_match,
                "accessibility_write_failed" to R.string.accessibility_write_failed,
                "accessibility_notification_title" to R.string.accessibility_notification_title,
                "accessibility_notification_text" to R.string.accessibility_notification_text,
                "monet_title" to R.string.monet_title,
                "monet_description" to R.string.monet_description,
                "monet_applied_now" to R.string.monet_applied_now,
                "monet_applied_reading" to R.string.monet_applied_reading,
                "monet_seed" to R.string.monet_seed,
                "monet_hue" to R.string.monet_hue,
                "monet_saturation" to R.string.monet_saturation,
                "monet_from_wallpaper" to R.string.monet_from_wallpaper,
                "monet_style" to R.string.monet_style,
                "monet_use_wallpaper" to R.string.monet_use_wallpaper,
                "monet_applied" to R.string.monet_applied,
                "monet_not_confirmed" to R.string.monet_not_confirmed,
                "monet_write_failed" to R.string.monet_write_failed,
                "monet_wallpaper_system" to R.string.monet_wallpaper_system,
                "monet_wallpaper_miui" to R.string.monet_wallpaper_miui,
                "monet_wallpaper_none" to R.string.monet_wallpaper_none,
                "tab_merge_splits" to R.string.tab_merge_splits,
                "merge_splits_no_file" to R.string.merge_splits_no_file,
                "merge_splits_choose_hint" to R.string.merge_splits_choose_hint,
                "install_merge_title" to R.string.install_merge_title,
                "install_merge_desc" to R.string.install_merge_desc,
                "install_merge_mode_device" to R.string.install_merge_mode_device,
                "install_merge_mode_universal" to R.string.install_merge_mode_universal,
                "install_merge_advanced" to R.string.install_merge_advanced,
                "install_merge_base" to R.string.install_merge_base,
                "install_merge_device_match" to R.string.install_merge_device_match,
                "install_merge_save" to R.string.install_merge_save,
                "install_merge_done" to R.string.install_merge_done,
                "install_merge_failed" to R.string.install_merge_failed,
                "install_merge_merging" to R.string.install_merge_merging,
                "tab_wifi_passwords" to R.string.tab_wifi_passwords,
                "wifi_passwords_show" to R.string.wifi_passwords_show,
                "wifi_passwords_hide" to R.string.wifi_passwords_hide,
                "wifi_passwords_copy" to R.string.wifi_passwords_copy,
                "wifi_passwords_none" to R.string.wifi_passwords_none,
                "wifi_passwords_empty" to R.string.wifi_passwords_empty,
                "wifi_passwords_needs_shizuku" to R.string.wifi_passwords_needs_shizuku,
                "wifi_passwords_failed" to R.string.wifi_passwords_failed,
                "wifi_passwords_search_hint" to R.string.wifi_passwords_search_hint,
                "wifi_passwords_no_match" to R.string.wifi_passwords_no_match,
                "wifi_passwords_connected" to R.string.wifi_passwords_connected,
                "wifi_passwords_wifi_off" to R.string.wifi_passwords_wifi_off,
                "wifi_passwords_wifi_off_hint" to R.string.wifi_passwords_wifi_off_hint,
                "wifi_passwords_connected_toast" to R.string.wifi_passwords_connected_toast,
                "wifi_passwords_forget" to R.string.wifi_passwords_forget,
                "wifi_passwords_forget_message" to R.string.wifi_passwords_forget_message,
                "wifi_passwords_forgot" to R.string.wifi_passwords_forgot,
                "wifi_passwords_forget_all" to R.string.wifi_passwords_forget_all,
                "wifi_passwords_forget_all_message" to R.string.wifi_passwords_forget_all_message,
                "wifi_passwords_action_failed" to R.string.wifi_passwords_action_failed,
                "wifi_backup_export" to R.string.wifi_backup_export,
                "wifi_backup_import" to R.string.wifi_backup_import,
                "wifi_backup_password" to R.string.wifi_backup_password,
                "wifi_backup_unreadable" to R.string.wifi_backup_unreadable,
                "wifi_backup_unwritable" to R.string.wifi_backup_unwritable,
            )
        )
    }

    private fun registerWave4Strings() {
        ExtensionStrings.registerPlurals(
            mapOf(
                "activities_apps_count" to R.plurals.activities_apps_count,
                "activities_count" to R.plurals.activities_count,
                "log_pulled" to R.plurals.log_pulled,
                "log_capture_running" to R.plurals.log_capture_running,
                "files_dialog_delete_title" to R.plurals.files_dialog_delete_title,
            )
        )
        ExtensionStrings.registerAll(
            mapOf(
                "tab_activities" to R.string.tab_activities,
                "activities_empty" to R.string.activities_empty,
                "activities_needs_shizuku" to R.string.activities_needs_shizuku,
                "activities_refused" to R.string.activities_refused,
                "activities_long_press" to R.string.activities_long_press,
                "activities_other_user" to R.string.activities_other_user,
                "activities_user_paused" to R.string.activities_user_paused,
                "activities_user_stopped" to R.string.activities_user_stopped,
                "activities_detail_activity" to R.string.activities_detail_activity,
                "activities_detail_state" to R.string.activities_detail_state,
                "activities_launcher" to R.string.activities_launcher,
                "activities_exported" to R.string.activities_exported,
                "activities_not_exported" to R.string.activities_not_exported,
                "activities_open" to R.string.activities_open,
                "activities_edit_as_intent" to R.string.activities_edit_as_intent,
                "activities_copied" to R.string.activities_copied,
                "activities_saved" to R.string.activities_saved,
                "activities_unsave" to R.string.activities_unsave,
                "activities_gone" to R.string.activities_gone,
                "tab_intent_builder" to R.string.tab_intent_builder,
                "intent_builder_note" to R.string.intent_builder_note,
                "intent_uri" to R.string.intent_uri,
                "intent_uri_load" to R.string.intent_uri_load,
                "intent_uri_invalid" to R.string.intent_uri_invalid,
                "intent_type" to R.string.intent_type,
                "intent_component" to R.string.intent_component,
                "intent_categories" to R.string.intent_categories,
                "intent_operation_activity" to R.string.intent_operation_activity,
                "intent_operation_broadcast" to R.string.intent_operation_broadcast,
                "intent_choose_activity" to R.string.intent_choose_activity,
                "intent_picking" to R.string.intent_picking,
                "intent_targets" to R.string.intent_targets,
                "intent_targets_none" to R.string.intent_targets_none,
                "intent_send_broadcast" to R.string.intent_send_broadcast,
                "intent_broadcast_refused" to R.string.intent_broadcast_refused,
                "intent_extras" to R.string.intent_extras,
                "intent_extra_add" to R.string.intent_extra_add,
                "intent_extra_remove" to R.string.intent_extra_remove,
                "intent_key" to R.string.intent_key,
                "intent_value" to R.string.intent_value,
                "intent_flags" to R.string.intent_flags,
                "intent_nothing" to R.string.intent_nothing,
                "intent_refused" to R.string.intent_refused,
                "action" to R.string.action,
                "data" to R.string.data,
                "package_label" to R.string.package_label,
                "apps" to R.string.apps,
                "apps_no_match" to R.string.apps_no_match,
                "apps_empty" to R.string.apps_empty,
                "search_apps" to R.string.search_apps,
                "save" to R.string.save,
                "copy" to R.string.copy,
                "start" to R.string.start,
                "stop" to R.string.stop,
                "clear" to R.string.clear,
                "delete" to R.string.delete,
                "name" to R.string.name,
                "rename" to R.string.rename,
                "saved" to R.string.saved,
                "history" to R.string.history,
                "choose" to R.string.choose,
                "install" to R.string.install,
                "apply" to R.string.apply,
                "shell" to R.string.shell,
                "app_ops" to R.string.app_ops,
                "app_ops_needs_shizuku" to R.string.app_ops_needs_shizuku,
                "app_ops_empty" to R.string.app_ops_empty,
                "manage_tab_per_app" to R.string.manage_tab_per_app,
                "manage_tab_per_permission" to R.string.manage_tab_per_permission,
                "manage_filter_empty" to R.string.manage_filter_empty,
                "manage_empty" to R.string.manage_empty,
                "set_app_op" to R.string.set_app_op,
                "manage_bulk_note" to R.string.manage_bulk_note,
                "manage_bulk_pinned_note" to R.string.manage_bulk_pinned_note,
                "manage_bulk_mode" to R.string.manage_bulk_mode,
                "manage_bulk_review" to R.string.manage_bulk_review,
                "manage_bulk_confirm_title" to R.string.manage_bulk_confirm_title,
                "manage_bulk_confirm_op" to R.string.manage_bulk_confirm_op,
                "manage_bulk_confirm_mode" to R.string.manage_bulk_confirm_mode,
                "manage_bulk_confirm_targets" to R.string.manage_bulk_confirm_targets,
                "manage_bulk_confirm_warning" to R.string.manage_bulk_confirm_warning,
                "manage_bulk_progress_title" to R.string.manage_bulk_progress_title,
                "manage_bulk_result_title" to R.string.manage_bulk_result_title,
                "manage_bulk_result_changed" to R.string.manage_bulk_result_changed,
                "manage_bulk_result_failed" to R.string.manage_bulk_result_failed,
                "manage_bulk_result_failed_hint" to R.string.manage_bulk_result_failed_hint,
                "manage_bulk_failures_only" to R.string.manage_bulk_failures_only,
                "labs_bulk_progress" to R.string.labs_bulk_progress,
                "labs_bulk_result_summary" to R.string.labs_bulk_result_summary,
                "search_ops" to R.string.search_ops,
                "default_label" to R.string.default_label,
                "allow" to R.string.allow,
                "app_op_mode_ignore" to R.string.app_op_mode_ignore,
                "deny" to R.string.deny,
                "app_action_failed" to R.string.app_action_failed,
                "app_management_sort_last_added" to R.string.app_management_sort_last_added,
                "updated" to R.string.updated,
                "app_management_sort_alphabetical" to R.string.app_management_sort_alphabetical,
                "tab_log" to R.string.tab_log,
                "log_search_hint" to R.string.log_search_hint,
                "log_empty" to R.string.log_empty,
                "log_refresh" to R.string.log_refresh,
                "log_cleared" to R.string.log_cleared,
                "log_saved" to R.string.log_saved,
                "log_nothing_to_save" to R.string.log_nothing_to_save,
                "log_tab_app" to R.string.log_tab_app,
                "log_tab_capture" to R.string.log_tab_capture,
                "log_capture_device" to R.string.log_capture_device,
                "log_capture_choose" to R.string.log_capture_choose,
                "log_capture_idle" to R.string.log_capture_idle,
                "log_capture_empty" to R.string.log_capture_empty,
                "log_capture_jump" to R.string.log_capture_jump,
                "log_capture_needs_shizuku" to R.string.log_capture_needs_shizuku,
                "log_capture_stopped_size" to R.string.log_capture_stopped_size,
                "log_capture_stopped_time" to R.string.log_capture_stopped_time,
                "log_capture_stopped_ended" to R.string.log_capture_stopped_ended,
                "log_session_share" to R.string.log_session_share,
                "log_session_busy" to R.string.log_session_busy,
                "log_session_running" to R.string.log_session_running,
                "log_share_failed" to R.string.log_share_failed,
                "log_session_deleted" to R.string.log_session_deleted,
                "tab_files" to R.string.tab_files,
                "files_root_internal" to R.string.files_root_internal,
                "files_root_app_obb" to R.string.files_root_app_obb,
                "files_root_tmp" to R.string.files_root_tmp,
                "files_root_root" to R.string.files_root_root,
                "system" to R.string.system,
                "files_empty" to R.string.files_empty,
                "files_all_hidden" to R.string.files_all_hidden,
                "files_sort_name" to R.string.files_sort_name,
                "files_sort_size" to R.string.files_sort_size,
                "files_sort_modified" to R.string.files_sort_modified,
                "files_sort_ascending" to R.string.files_sort_ascending,
                "files_sort_descending" to R.string.files_sort_descending,
                "files_show_hidden" to R.string.files_show_hidden,
                "files_hide_hidden" to R.string.files_hide_hidden,
                "files_failed" to R.string.files_failed,
                "files_needs_shizuku" to R.string.files_needs_shizuku,
                "files_preview_binary" to R.string.files_preview_binary,
                "files_preview_failed" to R.string.files_preview_failed,
                "files_preview_truncated" to R.string.files_preview_truncated,
                "files_action_cut" to R.string.files_action_cut,
                "files_action_paste_copy" to R.string.files_action_paste_copy,
                "files_action_paste_move" to R.string.files_action_paste_move,
                "files_action_compress" to R.string.files_action_compress,
                "files_action_new_folder" to R.string.files_action_new_folder,
                "files_dialog_compress" to R.string.files_dialog_compress,
                "files_dialog_delete_message" to R.string.files_dialog_delete_message,
                "files_working_copying" to R.string.files_working_copying,
                "files_working_moving" to R.string.files_working_moving,
                "files_working_deleting" to R.string.files_working_deleting,
                "files_working_compressing" to R.string.files_working_compressing,
                "files_working_extracting" to R.string.files_working_extracting,
                "device_refresh" to R.string.device_refresh,
                "tab_install" to R.string.tab_install,
                "install_no_file" to R.string.install_no_file,
                "install_add" to R.string.install_add,
                "install_cancel" to R.string.install_cancel,
                "install_unread" to R.string.install_unread,
                "install_choose_hint" to R.string.install_choose_hint,
                "install_running" to R.string.install_running,
                "install_done" to R.string.install_done,
                "install_open" to R.string.install_open,
                "install_open_failed" to R.string.install_open_failed,
                "install_options_heading" to R.string.install_options_heading,
                "install_instant" to R.string.install_instant,
                "install_instant_desc" to R.string.install_instant_desc,
                "install_rollback" to R.string.install_rollback,
                "install_rollback_desc" to R.string.install_rollback_desc,
                "install_ignore_dexopt" to R.string.install_ignore_dexopt,
                "install_ignore_dexopt_desc" to R.string.install_ignore_dexopt_desc,
                "install_dexopt" to R.string.install_dexopt,
                "install_dexopt_default" to R.string.install_dexopt_default,
                "install_dexopt_verify" to R.string.install_dexopt_verify,
                "install_dexopt_quicken" to R.string.install_dexopt_quicken,
                "install_dexopt_speed_profile" to R.string.install_dexopt_speed_profile,
                "install_dexopt_speed" to R.string.install_dexopt_speed,
                "install_dexopt_everything" to R.string.install_dexopt_everything,
                "install_referrer" to R.string.install_referrer,
                "install_referrer_desc" to R.string.install_referrer_desc,
                "install_details_reading" to R.string.install_details_reading,
                "install_details_unreadable" to R.string.install_details_unreadable,
                "install_details_permissions" to R.string.install_details_permissions,
                "install_details_not_installed" to R.string.install_details_not_installed,
                "install_details_not_installed_note" to R.string.install_details_not_installed_note,
                "install_details_waiting_shell" to R.string.install_details_waiting_shell,
                "install_details_update" to R.string.install_details_update,
                "install_details_downgrade" to R.string.install_details_downgrade,
                "install_details_same" to R.string.install_details_same,
                "install_option_unsupported" to R.string.install_option_unsupported,
                "install_failed" to R.string.install_failed,
                "install_needs_shizuku" to R.string.install_needs_shizuku,
                "install_replace" to R.string.install_replace,
                "install_replace_desc" to R.string.install_replace_desc,
                "install_grant_all" to R.string.install_grant_all,
                "install_grant_all_desc" to R.string.install_grant_all_desc,
                "install_allow_test" to R.string.install_allow_test,
                "install_allow_test_desc" to R.string.install_allow_test_desc,
                "install_keep_running" to R.string.install_keep_running,
                "install_keep_running_desc" to R.string.install_keep_running_desc,
                "install_skip_verification" to R.string.install_skip_verification,
                "install_skip_verification_desc" to R.string.install_skip_verification_desc,
                "install_bypass_sdk" to R.string.install_bypass_sdk,
                "install_bypass_sdk_desc" to R.string.install_bypass_sdk_desc,
                "install_user" to R.string.install_user,
                "install_user_current" to R.string.install_user_current,
                "install_user_all" to R.string.install_user_all,
                "install_location" to R.string.install_location,
                "install_location_internal" to R.string.install_location_internal,
                "install_location_shared" to R.string.install_location_shared,
                "install_spoof_source" to R.string.install_spoof_source,
                "install_spoof_source_desc" to R.string.install_spoof_source_desc,
                "install_source_presets" to R.string.install_source_presets,
                "install_source_none" to R.string.install_source_none,
                "install_source_play_store" to R.string.install_source_play_store,
                "install_source_google_package_installer" to R.string.install_source_google_package_installer,
                "install_source_aosp_package_installer" to R.string.install_source_aosp_package_installer,
                "automatic" to R.string.automatic,
                "version" to R.string.version,
                "target_sdk" to R.string.target_sdk,
                "installed" to R.string.installed,
                "intents_remove_app" to R.string.intents_remove_app,
                "shell_backend_shizuku_status" to R.string.shell_backend_shizuku_status,
                "shell_backend_offline" to R.string.shell_backend_offline,
                "shell_needs_a_backend" to R.string.shell_needs_a_backend,
                "shell_search" to R.string.shell_search,
                "shell_search_hint" to R.string.shell_search_hint,
                "shell_search_position" to R.string.shell_search_position,
                "shell_search_previous" to R.string.shell_search_previous,
                "shell_search_next" to R.string.shell_search_next,
                "shell_search_close" to R.string.shell_search_close,
                "shell_output_save_failed" to R.string.shell_output_save_failed,
                "shell_expand" to R.string.shell_expand,
                "shell_collapse" to R.string.shell_collapse,
                "shell_library" to R.string.shell_library,
                "shell_library_hint" to R.string.shell_library_hint,
                "shell_library_empty" to R.string.shell_library_empty,
                "shell_variables_title" to R.string.shell_variables_title,
                "shell_variables_pick_app" to R.string.shell_variables_pick_app,
                "shell_history_empty" to R.string.shell_history_empty,
                "shell_history_run" to R.string.shell_history_run,
                "shell_history_forget" to R.string.shell_history_forget,
                "shell_bookmark_save" to R.string.shell_bookmark_save,
                "run" to R.string.run,
                "shell_bookmark_sort_newest" to R.string.shell_bookmark_sort_newest,
                "shell_bookmark_empty" to R.string.shell_bookmark_empty,
                "shell_quick_apps" to R.string.shell_quick_apps,
                "shell_quick_app_ops" to R.string.shell_quick_app_ops,
                "shell_paste" to R.string.shell_paste,
                "shell_paste_empty" to R.string.shell_paste_empty,
                "shell_jump_to_newest" to R.string.shell_jump_to_newest,
                "shell_input_hint" to R.string.shell_input_hint,
                "shell_copy_too_large" to R.string.shell_copy_too_large,
                "shell_copy_failed" to R.string.shell_copy_failed,
                "shell_history_previous" to R.string.shell_history_previous,
                "shell_history_next" to R.string.shell_history_next,
                "toast_copied_to_clipboard" to R.string.toast_copied_to_clipboard,
                "action_undo" to R.string.action_undo,
                "battery" to R.string.battery,
                "storage" to R.string.storage,
                "device" to R.string.device,
                "grant_permission" to R.string.grant_permission,
                "revoke_permission" to R.string.revoke_permission,
                "force_stop" to R.string.force_stop,
            )
        )
    }
}

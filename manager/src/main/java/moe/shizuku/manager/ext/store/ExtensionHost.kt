package moe.shizuku.manager.ext.store

import android.content.Context
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.cap.AccessibilityCapability
import moe.shizuku.manager.ext.cap.AppOpsCapability
import moe.shizuku.manager.ext.cap.AppsReadCapability
import moe.shizuku.manager.ext.cap.CapabilityProvider
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreCapability
import moe.shizuku.manager.ext.cap.DeviceInfoCapability
import moe.shizuku.manager.ext.cap.DisplayCapability
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.ExtensionStrings
import moe.shizuku.manager.ext.cap.FirewallCapability
import moe.shizuku.manager.ext.cap.ForceDarkCapability
import moe.shizuku.manager.ext.cap.GatesCapability
import moe.shizuku.manager.ext.cap.MergeSplitsCapability
import moe.shizuku.manager.ext.cap.MonetCapability
import moe.shizuku.manager.ext.cap.PinsCapability
import moe.shizuku.manager.ext.cap.PowerCapability
import moe.shizuku.manager.ext.cap.PowerThermalCapability
import moe.shizuku.manager.ext.cap.PrefsCapability
import moe.shizuku.manager.ext.cap.QuickTilesCapability
import moe.shizuku.manager.ext.cap.RingerLockCapability
import moe.shizuku.manager.ext.cap.RotationCapability
import moe.shizuku.manager.ext.cap.WifiCapability
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.vm.LuaError
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.WatchCause
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.toolbox.BackupApps
import moe.shizuku.manager.toolbox.BackupFile
import moe.shizuku.manager.toolbox.ForegroundHold
import moe.shizuku.manager.toolbox.SliceBackup
import moe.shizuku.manager.toolbox.WatchNotice
import moe.shizuku.manager.toolbox.WhenAbsent
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAlive
import moe.shizuku.manager.toolbox.accessibility.AccessibilityKeepAliveService
import moe.shizuku.manager.toolbox.autostart.AutoStartGate
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold
import moe.shizuku.manager.toolbox.ringerlock.RingerLock
import moe.shizuku.manager.toolbox.ringerlock.RingerLockService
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
            registerWave2Strings()
            registerWave3Strings()
            registryRef = null
            runnerRef = null
            val builtIns = store(app).listBuiltIn().associateBy { it.manifest.id.value }
            builtIns["firewall"]?.let { fw ->
                switchRegistry["firewall"] = ExtensionLabSwitch(fw, "FIREWALL", R.string.firewall)
            }
            builtIns["autostart"]?.let { ext ->
                switchRegistry["autostart"] = ExtensionLabSwitch(ext, "AUTOSTART", R.string.tab_autostart)
            }
            builtIns["forcedark"]?.let { ext ->
                switchRegistry["forcedark"] = ExtensionLabSwitch(ext, "FORCE_DARK", R.string.tab_force_dark)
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

    fun setExtensionEnabled(context: Context, extension: InstalledExtension, enabled: Boolean) {
        val extStore = store(context)
        val id = extension.manifest.id
        extStore.cacheManifest(extension.manifest)
        extStore.setEnabled(id, enabled)
        if (!enabled) {
            val session = synchronized(this) { activeSessions.remove(id) }
            session?.close()
            when (id.value) {
                "forcedark",
                "rotation" -> HidingWatchService.refresh(context.applicationContext)
                "ringerlock" -> RingerLockService.refresh(context.applicationContext)
                "accessibility" -> AccessibilityKeepAliveService.refresh(context.applicationContext)
            }
        } else {
            when (id.value) {
                "forcedark",
                "rotation" -> HidingWatchService.refresh(context.applicationContext)
                "ringerlock" -> RingerLockService.refresh(context.applicationContext)
                "accessibility" -> AccessibilityKeepAliveService.refresh(context.applicationContext)
            }
        }
    }

    fun store(context: Context = ShizukuApplication.appContext): ExtensionStore =
        storeRef ?: synchronized(this) {
            storeRef ?: ExtensionStore(context.applicationContext).also { storeRef = it }
        }

    fun registry(context: Context = ShizukuApplication.appContext): CapabilityRegistry =
        registryRef ?: synchronized(this) {
            registryRef
                ?: CapabilityRegistry(
                    buildList {
                        add(CoreCapability(context.applicationContext))
                        add(PrefsCapability(context.applicationContext))
                        add(PinsCapability())
                        add(GatesCapability())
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
                ).also { runnerRef = it }
        }

    fun onServerStarted(context: Context = ShizukuApplication.appContext, uid: Int) {
        val extStore = store(context)
        val payload =
            LuaValue.map(
                "uid" to LuaValue.of(uid),
                "sdk" to LuaValue.of(Build.VERSION.SDK_INT),
            )
        (extStore.listBuiltIn() + extStore.listUser()).forEach { ext ->
            if (!ext.enabled || !ext.manifest.hooks.onServerStart) return@forEach
            val _ = runCatching { callHook(ext, "on_server_start", payload, context) }
        }
    }

    fun listToolboxItems(context: Context = ShizukuApplication.appContext): List<ExtensionToolboxItem> {
        val extStore = store(context)
        val builtIn = extStore.listBuiltIn()
        val user = extStore.listUser().filter { it.enabled }
        return (builtIn + user).map(::ExtensionToolboxItem)
    }

    fun listAllToolboxItems(context: Context = ShizukuApplication.appContext): List<ExtensionToolboxItem> {
        val extStore = store(context)
        return (extStore.listBuiltIn() + extStore.listUser()).map(::ExtensionToolboxItem)
    }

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
            )
        synchronized(this) { activeSessions[extension.manifest.id] = session }
        return session
    }

    fun onSessionClosed(id: ExtensionId, session: ExtensionSession) {
        synchronized(this) {
            if (activeSessions[id] === session) activeSessions.remove(id)
        }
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
}

package moe.shizuku.manager.ext.store

import android.content.Context
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.cap.AppOpsCapability
import moe.shizuku.manager.ext.cap.AppsReadCapability
import moe.shizuku.manager.ext.cap.CapabilityProvider
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreCapability
import moe.shizuku.manager.ext.cap.DeviceInfoCapability
import moe.shizuku.manager.ext.cap.DisplayCapability
import moe.shizuku.manager.ext.cap.ExtensionStrings
import moe.shizuku.manager.ext.cap.FirewallCapability
import moe.shizuku.manager.ext.cap.ForceDarkCapability
import moe.shizuku.manager.ext.cap.GatesCapability
import moe.shizuku.manager.ext.cap.PinsCapability
import moe.shizuku.manager.ext.cap.PowerCapability
import moe.shizuku.manager.ext.cap.PowerThermalCapability
import moe.shizuku.manager.ext.cap.PrefsCapability
import moe.shizuku.manager.ext.cap.QuickTilesCapability
import moe.shizuku.manager.ext.cap.RingerLockCapability
import moe.shizuku.manager.ext.cap.RotationCapability
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.log.HidingWhat
import moe.shizuku.manager.log.WatchCause
import moe.shizuku.manager.manage.AppOps
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.toolbox.BackupApps
import moe.shizuku.manager.toolbox.ForegroundHold
import moe.shizuku.manager.toolbox.SliceBackup
import moe.shizuku.manager.toolbox.WatchNotice
import moe.shizuku.manager.toolbox.autostart.AutoStartGate
import moe.shizuku.manager.toolbox.forcedark.ForceDark
import moe.shizuku.manager.toolbox.forcedark.ForceDarkHold
import moe.shizuku.manager.toolbox.ringerlock.RingerLock
import moe.shizuku.manager.toolbox.ringerlock.RingerLockService
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.R

interface ExtensionLifecycle {
    fun wantsTheUnlock(): Boolean = false

    fun start(context: Context, cause: WatchCause) = Unit
}

/** Single host facade for loading, executing, and managing Lua extensions across UI, tiles, and widgets. */
object ExtensionHost {
    private val extraProviders = mutableListOf<CapabilityProvider>()
    private val switchRegistry = mutableMapOf<String, LabSwitch>()
    private val foregroundHoldRegistry = mutableListOf<ForegroundHold>()
    private val backupRegistry = mutableListOf<SliceBackup>()
    private val lifecycleRegistry = mutableListOf<ExtensionLifecycle>()

    @Volatile private var builtInsInitialized = false
    @Volatile private var storeRef: ExtensionStore? = null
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
            registerWave2Strings()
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
            foregroundHoldRegistry.add(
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
                object : ExtensionLifecycle {
                    override fun wantsTheUnlock() = RingerLock.hasWorkToDo()

                    override fun start(context: Context, cause: WatchCause) =
                        RingerLockService.startIfEnabled(context, cause)
                }
            )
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

    fun registerForegroundHold(hold: ForegroundHold) {
        synchronized(this) { foregroundHoldRegistry.add(hold) }
    }

    fun foregroundHolds(): List<ForegroundHold> = synchronized(this) { foregroundHoldRegistry.toList() }

    fun registerBackup(backup: SliceBackup) {
        synchronized(this) { backupRegistry.add(backup) }
    }

    fun backups(): List<SliceBackup> = synchronized(this) { backupRegistry.toList() }

    fun registerLifecycle(hook: ExtensionLifecycle) {
        synchronized(this) { lifecycleRegistry.add(hook) }
    }

    fun wantsTheUnlock(): Boolean = synchronized(this) { lifecycleRegistry.any { it.wantsTheUnlock() } }

    fun startAll(context: Context, cause: WatchCause) {
        val hooks = synchronized(this) { lifecycleRegistry.toList() }
        hooks.forEach { it.start(context, cause) }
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
                ).also { runnerRef = it }
        }

    fun listToolboxItems(context: Context = ShizukuApplication.appContext): List<ExtensionToolboxItem> {
        val extStore = store(context)
        val builtIn = extStore.listBuiltIn()
        val user = extStore.listUser().filter { it.enabled }
        return (builtIn + user).map(::ExtensionToolboxItem)
    }

    fun findByRoute(route: String, context: Context = ShizukuApplication.appContext): ExtensionToolboxItem? =
        listToolboxItems(context).firstOrNull { it.route == route }

    fun createSession(
        extension: InstalledExtension,
        context: Context = ShizukuApplication.appContext,
    ): ExtensionSession {
        val extStore = store(context)
        return ExtensionSession(
            manifest = extension.manifest,
            preludeSource = extStore.preludeSource(),
            entrySource = extStore.readEntrySource(extension),
            moduleLoader = { mod -> extStore.readModuleSource(extension, mod) },
            capabilities = registry(context),
        )
    }

    fun callHook(
        extension: InstalledExtension,
        hookName: String,
        arg: LuaValue = LuaValue.Nil,
        context: Context = ShizukuApplication.appContext,
    ): LuaResult<LuaValue> {
        val extStore = store(context)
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
}

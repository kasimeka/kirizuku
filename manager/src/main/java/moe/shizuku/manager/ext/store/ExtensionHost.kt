package moe.shizuku.manager.ext.store

import android.content.Context
import moe.shizuku.manager.ShizukuApplication
import moe.shizuku.manager.ext.cap.AppsReadCapability
import moe.shizuku.manager.ext.cap.CapabilityProvider
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreCapability
import moe.shizuku.manager.ext.cap.DisplayCapability
import moe.shizuku.manager.ext.cap.FirewallCapability
import moe.shizuku.manager.ext.cap.GatesCapability
import moe.shizuku.manager.ext.cap.PinsCapability
import moe.shizuku.manager.ext.cap.PowerCapability
import moe.shizuku.manager.ext.cap.PrefsCapability
import moe.shizuku.manager.ext.cap.QuickTilesCapability
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.R

/** Single host facade for loading, executing, and managing Lua extensions across UI, tiles, and widgets. */
object ExtensionHost {
    private val extraProviders = mutableListOf<CapabilityProvider>()
    private val switchRegistry = mutableMapOf<String, LabSwitch>()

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
            registryRef = null
            runnerRef = null
            store(app).listBuiltIn().firstOrNull { it.manifest.id.value == "firewall" }?.let { fw ->
                switchRegistry["firewall"] = ExtensionLabSwitch(fw, "FIREWALL", R.string.firewall)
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
}

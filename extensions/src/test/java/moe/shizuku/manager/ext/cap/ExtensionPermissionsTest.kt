package moe.shizuku.manager.ext.cap

import android.content.SharedPreferences
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiPermissionRequest
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermetic tests for runtime extension permissions and Shizuku-style grant lifetimes. */
class ExtensionPermissionsTest {

    private class FakeSharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues

        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor =
            object : SharedPreferences.Editor {
                private val pending = linkedMapOf<String, Any?>()
                private val removed = mutableSetOf<String>()
                private var cleared = false

                override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }

                override fun putStringSet(key: String?, values: MutableSet<String>?) = this

                override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }

                override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }

                override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }

                override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }

                override fun remove(key: String?) = apply { if (key != null) removed.add(key) }

                override fun clear() = apply { cleared = true }

                override fun commit(): Boolean {
                    apply()
                    return true
                }

                override fun apply() {
                    if (cleared) data.clear()
                    removed.forEach { data.remove(it) }
                    pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
                }
            }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
    }

    @Test
    fun `permanent timed once denied and revoke respect fake clock`() {
        var now = 1_000L
        val prefs = FakeSharedPreferences()
        val perms = ExtensionPermissions(prefs) { now }
        val ext = requireNotNull(ExtensionId.parse("demo"))

        assertTrue(perms.check(ext, Capability.APPS_READ))
        assertFalse(perms.check(ext, Capability.WIFI))

        perms.record(ext, Capability.WIFI, ExtensionGrant.Once)
        assertFalse(perms.check(ext, Capability.WIFI))

        perms.record(ext, Capability.WIFI, ExtensionGrant.Timed(now + 5_000L))
        assertTrue(perms.check(ext, Capability.WIFI))
        assertEquals(1, perms.listGrants(ext).size)

        now += 6_000L
        assertFalse(perms.check(ext, Capability.WIFI))
        assertEquals(0, perms.listGrants(ext).size)

        perms.record(ext, Capability.FIREWALL, ExtensionGrant.Permanent)
        assertTrue(perms.check(ext, Capability.FIREWALL))
        perms.record(ext, Capability.FIREWALL, ExtensionGrant.Denied)
        assertFalse(perms.check(ext, Capability.FIREWALL))

        perms.record(ext, Capability.FIREWALL, ExtensionGrant.Permanent)
        perms.record(ext, Capability.DISPLAY, ExtensionGrant.Permanent)
        assertEquals(2, perms.listGrants(ext).size)
        perms.revoke(ext, Capability.DISPLAY)
        assertEquals(1, perms.listGrants(ext).size)
        perms.revokeAll(ext)
        assertEquals(0, perms.listGrants(ext).size)
    }

    @Test
    fun `session prompts on sensitive await and caches permanent grant`() {
        val prefs = FakeSharedPreferences()
        val perms = ExtensionPermissions(prefs) { 10_000L }
        val prompts = mutableListOf<UiPermissionRequest>()
        val executed = mutableListOf<String>()
        val execLatch = AtomicReference(CountDownLatch(1))
        val promptLatch = AtomicReference(CountDownLatch(1))
        val registry =
            CapabilityRegistry(
                listOf(
                    object : CapabilityProvider {
                        override val capability: Capability = Capability.DISPLAY
                        override val sliceName: String = "display"

                        override fun requiresRuntimeGrant(method: String): Boolean = method != "read"

                        override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
                            executed.add(method)
                            execLatch.get().countDown()
                            return LuaValue.Bool(true)
                        }
                    }
                )
            )
        val manifest =
            (ManifestLoader.load(
                """
                return {
                  id = "permtest",
                  name = "Perm Test",
                  version = "1.0.0",
                  api = 1,
                  capabilities = { "display" },
                }
                """.trimIndent()
            ) as ManifestResult.Ok)
                .manifest
        val entry =
            """
            return {
              init = function()
                return { done = 0 }
              end,
              update = function(state, event)
                if event.type == "click" then
                  kiri.spawn(function()
                    kiri.await("display", event.id, {})
                    local s = kiri.state()
                    s.done = s.done + 1
                    kiri.commit(s)
                  end)
                end
                return state
              end,
              view = function(state)
                return kiri.ui.screen({ body = kiri.ui.note({ text = tostring(state.done) }) })
              end,
            }
            """.trimIndent()
        val prelude = File("src/main/assets/extensions/_prelude.lua").readText()
        val nextDecision = AtomicReference<ExtensionGrant>(ExtensionGrant.Denied)
        val ready = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)

        try {
            ExtensionSession(
                manifest = manifest,
                preludeSource = prelude,
                entrySource = entry,
                moduleLoader = { null },
                capabilities = registry,
                permissions = perms,
                permissionHandler = { req ->
                    prompts.add(req)
                    val decision = nextDecision.get()
                    promptLatch.get().countDown()
                    decision
                },
            ).use { session ->
                scope.launch {
                    session.state.collect { if (it is UiScreenState.Ready) ready.countDown() }
                }
                session.start()
                assertTrue(ready.await(3, TimeUnit.SECONDS))

                execLatch.set(CountDownLatch(1))
                session.dispatchClick("read")
                assertTrue("read did not execute", execLatch.get().await(3, TimeUnit.SECONDS))
                assertEquals(listOf("read"), executed)
                assertEquals(0, prompts.size)

                nextDecision.set(ExtensionGrant.Denied)
                promptLatch.set(CountDownLatch(1))
                session.dispatchClick("set_density")
                assertTrue("expected prompt for set_density", promptLatch.get().await(3, TimeUnit.SECONDS))
                assertEquals(1, prompts.size)
                assertEquals(listOf("read"), executed)

                nextDecision.set(ExtensionGrant.Once)
                execLatch.set(CountDownLatch(1))
                session.dispatchClick("set_density")
                assertTrue("set_density did not execute after Once grant", execLatch.get().await(3, TimeUnit.SECONDS))
                assertEquals(2, prompts.size)
                assertEquals(listOf("read", "set_density"), executed)

                nextDecision.set(ExtensionGrant.Permanent)
                execLatch.set(CountDownLatch(1))
                session.dispatchClick("set_size")
                assertTrue("set_size did not execute after Permanent grant", execLatch.get().await(3, TimeUnit.SECONDS))
                assertEquals(3, prompts.size)
                assertEquals(listOf("read", "set_density", "set_size"), executed)

                execLatch.set(CountDownLatch(1))
                session.dispatchClick("set_size")
                assertTrue("set_size did not execute on cached grant", execLatch.get().await(3, TimeUnit.SECONDS))
                assertEquals("permanent grant should not prompt again", 3, prompts.size)
                assertEquals(listOf("read", "set_density", "set_size", "set_size"), executed)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `on_server_start enforces runtime grants in headless runner`() {
        val prefs = FakeSharedPreferences()
        val perms = ExtensionPermissions(prefs) { 1_000L }
        val calls = mutableListOf<String>()
        val registry =
            CapabilityRegistry(
                listOf(
                    object : CapabilityProvider {
                        override val capability: Capability = Capability.DISPLAY
                        override val sliceName: String = "display"

                        override fun requiresRuntimeGrant(method: String): Boolean = true

                        override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
                            calls.add(method)
                            return LuaValue.Bool(true)
                        }
                    }
                )
            )
        val manifest =
            (ManifestLoader.load(
                """
                return {
                  id = "boot_mod",
                  name = "Boot Mod",
                  version = "1.0.0",
                  api = 1,
                  has_ui = false,
                  capabilities = { "display" },
                  hooks = { on_server_start = true },
                }
                """.trimIndent()
            ) as ManifestResult.Ok)
                .manifest
        assertFalse(manifest.hasUi)
        assertTrue(manifest.hooks.onServerStart)
        val entry =
            """
            return {
              on_server_start = function(info)
                kiri.call("display", "set_density", { density = info.uid })
              end,
            }
            """.trimIndent()
        val prelude = File("src/main/assets/extensions/_prelude.lua").readText()
        val runner = ExtensionHeadlessRunner(prelude, registry, perms)
        val payload = LuaValue.map("uid" to LuaValue.of(2000), "sdk" to LuaValue.of(36))

        val denied = runner.callHook(manifest, entry, "on_server_start", payload)
        assertTrue("expected permission denial before grant", denied is LuaResult.Err)
        assertTrue(calls.isEmpty())

        perms.record(manifest.id, Capability.DISPLAY, ExtensionGrant.Permanent)
        val allowed = runner.callHook(manifest, entry, "on_server_start", payload)
        assertTrue("expected success after grant: $allowed", allowed is LuaResult.Ok)
        assertEquals(listOf("set_density"), calls)
    }
}

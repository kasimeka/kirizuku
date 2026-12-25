package moe.shizuku.manager.ext.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaVmTest {

    @Test
    fun `loads chunk and calls function with TLV args`() {
        LuaVm(VmLimits.HEADLESS).use { vm ->
            val loaded = vm.loadChunk("math.lua", "function sum(a) return a.x + a.y end")
            assertTrue("expected Ok, got $loaded", loaded is LuaResult.Ok)
            val result = vm.call("sum", LuaValue.map("x" to LuaValue.of(12), "y" to LuaValue.of(30)))
            assertEquals(LuaResult.Ok(LuaValue.of(42)), result)
        }
    }

    @Test
    fun `rejects binary lua bytecode`() {
        LuaVm(VmLimits.MANIFEST).use { vm ->
            val loaded = vm.loadChunk("evil.lua", "\u001bLuaT\u0000")
            assertTrue("expected BytecodeForbidden, got $loaded", loaded is LuaResult.Err && loaded.error is LuaError.BytecodeForbidden)
        }
    }

    @Test
    fun `enforces memory limit`() {
        LuaVm(VmLimits(bytesMax = 128L * 1024L, instructionsMax = 500_000L)).use { vm ->
            val loaded =
                vm.loadChunk(
                    "oom.lua",
                    "function blow() local t = {} for i = 1, 100000 do t[i] = string.rep('x', 1024) end end",
                )
            assertTrue(loaded is LuaResult.Ok)
            val result = vm.call("blow")
            assertTrue("expected MemoryLimit, got $result", result is LuaResult.Err && result.error is LuaError.MemoryLimit)
        }
    }

    @Test
    fun `enforces instruction budget`() {
        LuaVm(VmLimits(bytesMax = 1024L * 1024L, instructionsMax = 20_000L)).use { vm ->
            val loaded = vm.loadChunk("spin.lua", "function spin() while true do end end")
            assertTrue(loaded is LuaResult.Ok)
            val result = vm.call("spin")
            assertTrue("expected BudgetExceeded, got $result", result is LuaResult.Err && result.error is LuaError.BudgetExceeded)
        }
    }

    @Test
    fun `strips unsafe globals`() {
        LuaVm(VmLimits.HEADLESS).use { vm ->
            val loaded =
                vm.loadChunk(
                    "sandbox.lua",
                    """
                    function check()
                        return {
                            os = os == nil,
                            io = io == nil,
                            debug = debug == nil,
                            package = package == nil,
                            load = load == nil,
                            dofile = dofile == nil,
                            loadfile = loadfile == nil,
                            collectgarbage = collectgarbage == nil,
                        }
                    end
                    """.trimIndent(),
                )
            assertTrue(loaded is LuaResult.Ok)
            val result = vm.call("check") as LuaResult.Ok
            val map = result.value.asMapOrNull()!!
            map.forEach { (name, value) ->
                assertEquals("$name should be nil", LuaValue.Bool(true), value)
            }
        }
    }

    @Test
    fun `dispatches host callbacks and propagates errors`() {
        LuaVm(VmLimits.HEADLESS).use { vm ->
            val loaded =
                vm.loadChunk(
                    "cb.lua",
                    """
                    function echo(arg)
                        return kiri._host_call("echo", "ping", arg)
                    end
                    function boom()
                        return kiri._host_call("secret", "read", nil)
                    end
                    """.trimIndent(),
                )
            assertTrue(loaded is LuaResult.Ok)

            val ok =
                vm.call("echo", LuaValue.of("hi")) { slice, method, args ->
                    assertEquals("echo", slice)
                    assertEquals("ping", method)
                    LuaValue.Str("got:${args.asStrOrNull()}")
                }
            assertEquals(LuaResult.Ok(LuaValue.Str("got:hi")), ok)

            val err =
                vm.call("boom") { slice, _, _ ->
                    throw SecurityException("capability $slice denied")
                }
            assertTrue("expected RuntimeError, got $err", err is LuaResult.Err && err.error.message.contains("denied"))
        }
    }
}

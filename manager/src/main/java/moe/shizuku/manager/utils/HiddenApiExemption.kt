package moe.shizuku.manager.utils

import java.util.concurrent.atomic.AtomicBoolean
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Single-invocation hidden-API exemption guard so Android 18+ runtimes never see repeated
 * exemption calls or fail process startup if one exemption path throws.
 */
object HiddenApiExemption {
    private val exempted = AtomicBoolean(false)
    private val lock = Any()

    fun ensureExempted(): Boolean {
        if (exempted.get()) return true
        synchronized(lock) {
            if (exempted.get()) return true
            val ok = tryHiddenApiBypass() || tryVmRuntimeFallback()
            if (ok) exempted.set(true)
            return ok
        }
    }

    private fun tryHiddenApiBypass(): Boolean =
        runCatching { HiddenApiBypass.setHiddenApiExemptions("") }.getOrDefault(false)

    private fun tryVmRuntimeFallback(): Boolean =
        runCatching {
                val vmRuntimeClass = Class.forName("dalvik.system.VMRuntime")
                val runtime = vmRuntimeClass.getDeclaredMethod("getRuntime").invoke(null) ?: return false
                val setExemptions =
                    vmRuntimeClass.getDeclaredMethod("setHiddenApiExemptions", Array<String>::class.java)
                val _ = setExemptions.invoke(runtime, arrayOf(""))
                true
            }
            .getOrDefault(false)
}

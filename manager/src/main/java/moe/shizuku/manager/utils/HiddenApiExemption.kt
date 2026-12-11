package moe.shizuku.manager.utils

import java.util.concurrent.atomic.AtomicBoolean
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Single-invocation hidden-API exemption guard so Android 18+ runtimes never see repeated
 * exemption calls or fail process startup if exemption setup throws.
 */
object HiddenApiExemption {
    private val exempted = AtomicBoolean(false)
    private val lock = Any()

    fun ensureExempted(): Boolean {
        if (exempted.get()) return true
        synchronized(lock) {
            if (exempted.get()) return true
            val ok =
                try {
                    HiddenApiBypass.setHiddenApiExemptions("")
                } catch (
                    // Only catch Exception so JVM Errors propagate; startup continues if hidden-API hook fails.
                    @Suppress("TooGenericExceptionCaught") _: Exception) {
                    false
                }
            if (ok) exempted.set(true)
            return ok
        }
    }
}

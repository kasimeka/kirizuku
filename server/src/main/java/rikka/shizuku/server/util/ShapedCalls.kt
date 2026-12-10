package rikka.shizuku.server.util

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kirizuku.log.Log
import kirizuku.log.ServerEvent

/** Hidden methods whose signatures differ across releases: every known shape is tried in turn. */
internal object ShapedCalls {

    /** On the public interface: ART refuses to invoke a method found on the package-private binder proxy. */
    fun overloads(owner: Class<*>, name: String): List<Method> = owner.methods.filter { it.name == name }

    /** Whether a call ran, apart from what it answered: a call that ran and returned null is an answer. */
    sealed interface Invocation {
        data class Ran(val result: Any?) : Invocation

        data object NotRun : Invocation
    }

    /**
     * Runs the first of [candidates] that fits. Only IllegalArgumentException (a shape mismatch) moves on: an
     * InvocationTargetException is the platform refusing a call it understood.
     */
    fun invokeFirst(method: Method, target: Any, vararg candidates: Array<out Any>): Invocation =
        candidates
            .asSequence()
            .filter { it.size == method.parameterTypes.size }
            .firstNotNullOfOrNull { invokeShaped(method, target, it) } ?: Invocation.NotRun

    /** The call made with [args], or null when [method] does not take that shape. */
    private fun invokeShaped(method: Method, target: Any, args: Array<out Any>): Invocation? =
        try {
            @Suppress("SpreadOperator") // Reflection takes the arguments as a vararg; the array is built per shape.
            Invocation.Ran(method.invoke(target, *args))
        } catch (_: IllegalArgumentException) {
            // A shape this method does not take: the next candidate is for it.
            null
        } catch (ex: InvocationTargetException) {
            Log.event(ServerEvent.PlatformCallRefused(ex.cause ?: ex))
            Invocation.NotRun
        } catch (
            // Any other failure of the reflective call ends the attempt with a record.
            @Suppress("TooGenericExceptionCaught") tr: Throwable) {
            Log.event(ServerEvent.PlatformCallFailed(tr))
            Invocation.NotRun
        }
}

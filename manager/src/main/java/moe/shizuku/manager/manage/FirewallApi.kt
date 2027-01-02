package moe.shizuku.manager.manage

import android.annotation.SuppressLint
import android.os.Build
import android.os.IBinder
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.FirewallEvent
import moe.shizuku.manager.log.Log
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServices

/**
 * `IConnectivityManager` as the shell, for ROMs whose `cmd connectivity` lacks the firewall verbs. ShizuWall's
 * technique (AhmetCanArslan, `f9a6ffa`); signatures from `IConnectivityManager.aidl`.
 */
object FirewallApi {

    /** `ConnectivityManager.FIREWALL_CHAIN_OEM_DENY_3` (hidden; pinned by a test). */
    const val CHAIN = 9

    /**
     * `ConnectivityManager.FIREWALL_CHAIN_OEM_DENY_1`, Android 13+. Apart from [CHAIN], which the user's rules are in.
     */
    const val CHAIN_TRIAL = 7

    /** `ConnectivityManager.FIREWALL_CHAIN_METERED_DENY_ADMIN`, Android 13+. */
    const val CHAIN_METERED = 12

    /** `ConnectivityManager.FIREWALL_RULE_ALLOW` and `FIREWALL_RULE_DENY`. */
    const val RULE_ALLOW = 1
    const val RULE_DENY = 2

    fun ruleFor(blocked: Boolean): Int = if (blocked) RULE_DENY else RULE_ALLOW

    /** The default rule means not blocked. */
    fun isBlocked(rule: Int?): Boolean? =
        when (rule) {
            RULE_DENY -> true
            RULE_ALLOW,
            RULE_DEFAULT -> false
            else -> null
        }

    /** `ConnectivityManager.FIREWALL_RULE_DEFAULT`. */
    private const val RULE_DEFAULT = 0

    /** Android 13 has setters but no getters, so only a definite opposite answer is a failure. */
    internal fun writeApplied(wrote: Boolean, requested: Boolean, observed: Boolean?): Boolean =
        wrote && (observed == null || observed == requested)

    fun chainEnabled(chain: Int = CHAIN): Boolean? = withService { service ->
        service.javaClass.getMethod("getFirewallChainEnabled", Int::class.javaPrimitiveType).invoke(service, chain)
            as Boolean
    }

    /** The call is void, so `invoke`'s null is not a refusal: reaching the end is success. */
    fun setChainEnabled(enabled: Boolean, chain: Int = CHAIN): Boolean =
        withService { service ->
            service.javaClass
                .getMethod(
                    "setFirewallChainEnabled",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                )
                .invoke(service, chain, enabled)
            true
        } == true

    fun blockedRule(uid: Int, chain: Int): Int? = withService { service ->
        service.javaClass
            .getMethod(
                "getUidFirewallRule",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            .invoke(service, chain, uid) as Int
    }

    /** Void, as [setChainEnabled]. Before Android 15 the metered chain has only its deny-list call. */
    fun setBlocked(uid: Int, blocked: Boolean, chain: Int): Boolean =
        withService { service ->
            if (chain == CHAIN_METERED && Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                service.javaClass
                    .getMethod(
                        "updateMeteredNetworkDenyList",
                        Int::class.javaPrimitiveType,
                        Boolean::class.javaPrimitiveType,
                    )
                    .invoke(service, uid, blocked)
            } else {
                service.javaClass
                    .getMethod(
                        "setUidFirewallRule",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
                    .invoke(service, chain, uid, ruleFor(blocked))
            }
            true
        } == true

    /** Fetched per call: cheap, and the service can restart under a cached proxy. */
    // The interface is hidden, so reflection is the only way to reach it.
    @SuppressLint("PrivateApi")
    private fun <T> withService(block: (Any) -> T): T? {
        val service =
            runCatching {
                    val binder: IBinder = checkNotNull(SystemServices.get("connectivity")) { "no connectivity service" }

                    Class.forName("android.net.IConnectivityManager\$Stub")
                        .getMethod("asInterface", IBinder::class.java)
                        .invoke(null, ShizukuBinderWrapper(binder))
                }
                .onFailure { Log.event(FirewallEvent(INTERFACE_UNREACHABLE, error = ErrorClass.of(it))) }
                .getOrNull() ?: return null

        return runCatching { block(service) }
            .onFailure { Log.event(FirewallEvent(INTERFACE_CALL_FAILED, error = ErrorClass.of(it))) }
            .getOrNull()
    }
}

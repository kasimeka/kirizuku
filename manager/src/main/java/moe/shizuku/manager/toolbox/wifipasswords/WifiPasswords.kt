package moe.shizuku.manager.toolbox.wifipasswords

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.net.wifi.WifiConfiguration
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.annotation.RequiresApi
import java.lang.reflect.InvocationTargetException
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.WifiEvent
import moe.shizuku.manager.utils.ShizukuStateMachine
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServices

/**
 * Saved wifi keys via `getPrivilegedConfiguredNetworks` as the uid Shizuku runs as (a public read gets `"*"`), reached
 * by reflection through [HiddenApiBypass]. Read only.
 */
object WifiPasswords {

    /**
     * The service checks the package name against the calling uid. Root has no package, and Android knows it by name.
     */
    private enum class Caller(val user: String, val packageName: String, val tag: String?) {
        SHELL("shell", "com.android.shell", "com.android.shell"),
        ROOT("root", "root", null),
    }

    private fun caller(): Caller = if (Shizuku.requireServer().uid == Process.ROOT_UID) Caller.ROOT else Caller.SHELL

    private const val ATTRIBUTION_KEY = "EXTRA_PARAM_KEY_ATTRIBUTION_SOURCE"

    private const val IWIFI_MANAGER_STUB = "android.net.wifi.IWifiManager\$Stub"

    private const val PRIVILEGED_NETWORKS = "getPrivilegedConfiguredNetworks"

    data class SavedNetwork(
        val ssid: String,
        val password: String,
        val security: String,
    )

    sealed interface Outcome {
        data class Networks(val items: List<SavedNetwork>) : Outcome

        object NoServer : Outcome

        object Failed : Outcome
    }

    // Reflection into a hidden system service can throw anything, and every failure is the same answer to the screen.
    @Suppress("TooGenericExceptionCaught")
    fun read(): Outcome {
        if (!ShizukuStateMachine.isRunning()) return NoServer

        return try {
            Outcome.Networks(networks())
        } catch (t: Exception) {
            val cause = (t as? InvocationTargetException)?.cause ?: t
            Log.event(WifiEvent(PASSWORDS_READ_FAILED, error = ErrorClass.of(cause)))
            Failed
        }
    }

    private fun networks(): List<SavedNetwork> {
        val service = service()
        val caller = caller()
        val extras =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Bundle().apply { putParcelable(ATTRIBUTION_KEY, attributionSource(caller)) }
            } else {
                null
            }

        return configuredNetworks(service, caller, extras)
            .mapNotNull(::network)
            // The store can hold several configs per SSID; keep the one with a key.
            .groupBy { it.ssid }
            .map { (_, copies) -> copies.firstOrNull { it.password.isNotEmpty() } ?: copies.first() }
            .sortedBy { it.ssid.lowercase() }
    }

    /** Through [ShizukuBinderWrapper], so the service sees the uid that Shizuku runs as. */
    @SuppressLint("PrivateApi") // the interface is hidden; reaching it by name is the point
    private fun service(): Any {
        val binder = ShizukuBinderWrapper(checkNotNull(SystemServices.get("wifi")) { "no wifi service" })
        val stub = Class.forName(IWIFI_MANAGER_STUB)
        return requireNotNull(HiddenApiBypass.invoke(stub, null, "asInterface", binder)) {
            "the wifi service has no binder"
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun attributionSource(caller: Caller) =
        AttributionSource.Builder(Shizuku.requireServer().uid)
            .setPackageName(caller.packageName)
            .setAttributionTag(caller.tag)
            .build()

    private enum class Shape {
        WITH_EXTRAS,
        PLAIN,
    }

    /** Asked which shape the service declares, not the SDK level, so a missing method is told apart from a refusal. */
    private fun configuredNetworks(service: Any, caller: Caller, extras: Bundle?): List<WifiConfiguration> {
        val shape = Shape.entries.firstOrNull { declares(service, it) } ?: return emptyList()
        return call(service, shape, caller, extras)?.let(::sliceList).orEmpty()
    }

    private fun declares(service: Any, shape: Shape): Boolean =
        runCatching {
                val type = service.javaClass
                val text = String::class.java
                when (shape) {
                    WITH_EXTRAS ->
                        HiddenApiBypass.getDeclaredMethod(type, PRIVILEGED_NETWORKS, text, text, Bundle::class.java)
                    PLAIN -> HiddenApiBypass.getDeclaredMethod(type, PRIVILEGED_NETWORKS, text, text)
                }
            }
            .isSuccess

    private fun call(service: Any, shape: Shape, caller: Caller, extras: Bundle?): Any? =
        when (shape) {
            // Only Android 13+ declares this shape, and there the extras are filled.
            WITH_EXTRAS ->
                HiddenApiBypass.invoke(
                    service.javaClass,
                    service,
                    PRIVILEGED_NETWORKS,
                    caller.user,
                    caller.packageName,
                    extras ?: Bundle(),
                )
            PLAIN ->
                HiddenApiBypass.invoke(
                    service.javaClass,
                    service,
                    PRIVILEGED_NETWORKS,
                    caller.user,
                    caller.packageName,
                )
        }

    /** `getList` is on a hidden base class, so it is looked for up the chain. */
    private fun sliceList(slice: Any): List<WifiConfiguration> {
        var type: Class<*>? = slice.javaClass
        while (type != null) {
            if (runCatching { HiddenApiBypass.getDeclaredMethod(type, "getList") }.isSuccess) {
                @Suppress("UNCHECKED_CAST")
                return (HiddenApiBypass.invoke(type, slice, "getList") as? List<WifiConfiguration>).orEmpty()
            }
            type = type.superclass
        }
        return emptyList()
    }

    private fun network(config: WifiConfiguration): SavedNetwork? {
        val ssid = config.SSID?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() } ?: return null

        return SavedNetwork(
            ssid = ssid,
            password = password(config),
            security = security(config),
        )
    }

    /** Unquoted: the quotes are the field's syntax, not the key. WEP has four slots, at most one set. */
    private fun password(config: WifiConfiguration): String {
        val psk = config.preSharedKey?.removeSurrounding("\"")
        if (!psk.isNullOrEmpty()) return psk

        return wepKeys(config).firstOrNull { !it.isNullOrBlank() }?.removeSurrounding("\"").orEmpty()
    }

    @Suppress("DEPRECATION")
    private fun wepKeys(config: WifiConfiguration): List<String?> = config.wepKeys.orEmpty().toList()

    /** WEP sets the same key-management bit as an open network, so its keys decide. */
    private fun security(config: WifiConfiguration): String {
        val allowed = config.allowedKeyManagement

        return when {
            allowed[WifiConfiguration.KeyMgmt.SAE] -> "WPA3"
            allowed[WifiConfiguration.KeyMgmt.OWE] -> "OWE"
            allowed[WifiConfiguration.KeyMgmt.WPA_PSK] ||
                allowed[WifiConfiguration.KeyMgmt.WPA_EAP] ||
                allowed[WifiConfiguration.KeyMgmt.WPA2_PSK] -> "WPA2"

            wepKeys(config).any { !it.isNullOrBlank() } -> "WEP"
            else -> "Open"
        }
    }
}

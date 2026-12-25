package moe.shizuku.manager.ext.cap

import android.content.Context
import androidx.core.net.toUri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.toolbox.wifipasswords.WifiBackup
import moe.shizuku.manager.toolbox.wifipasswords.WifiControl
import moe.shizuku.manager.toolbox.wifipasswords.WifiPasswords

/** Capability provider for `wifi` (saved networks, connect, forget, encrypted backup/restore). */
class WifiCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.WIFI
    override val sliceName: String = "wifi"

    override fun requiresRuntimeGrant(method: String): Boolean = method != "suggested_backup_name"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        return when (method) {
            "list_networks" -> listNetworks()
            "connect" -> {
                val ssid = m["ssid"].asStrOrNull().orEmpty()
                val security = m["security"].asStrOrNull().orEmpty()
                val password = m["password"].asStrOrNull().orEmpty()
                val join = runBlocking { WifiControl.connect(ssid, security, password) }
                LuaValue.map("result" to LuaValue.Str(join.name.lowercase()))
            }
            "forget" -> {
                val ssid = m["ssid"].asStrOrNull().orEmpty()
                val ok =
                    runBlocking {
                        val saved = WifiControl.saved()?.firstOrNull { it.ssid == ssid } ?: return@runBlocking false
                        WifiControl.forget(saved.id)
                    }
                LuaValue.Bool(ok)
            }
            "forget_all" -> {
                val count = runBlocking { WifiControl.forgetAll() }
                LuaValue.map("ok" to LuaValue.Bool(true), "count" to LuaValue.of(count))
            }
            "suggested_backup_name" -> {
                val format =
                    if (m["compressed"].asBoolOrNull() == true) WifiBackup.Format.COMPRESSED
                    else WifiBackup.Format.PLAIN
                val encrypted = !m["password"].asStrOrNull().isNullOrEmpty()
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                LuaValue.Str(WifiBackup.fileName(format, encrypted, stamp))
            }
            "export_backup" -> {
                val uriStr = m["uri"].asStrOrNull() ?: return LuaValue.map("ok" to LuaValue.Bool(false))
                val password = m["password"].asStrOrNull()?.ifEmpty { null }
                val format =
                    if (m["compressed"].asBoolOrNull() == true) WifiBackup.Format.COMPRESSED
                    else WifiBackup.Format.PLAIN
                val read = WifiPasswords.read()
                if (read !is WifiPasswords.Outcome.Networks) {
                    return LuaValue.map("ok" to LuaValue.Bool(false), "count" to LuaValue.of(0))
                }
                val nets = read.items.map { WifiBackup.Network(it.ssid, it.password, it.security) }
                val bytes = WifiBackup.encode(nets, format, password)
                val wrote =
                    runCatching {
                        context.contentResolver.openOutputStream(uriStr.toUri())?.use { it.write(bytes) } != null
                    }.getOrDefault(false)
                LuaValue.map("ok" to LuaValue.Bool(wrote), "count" to LuaValue.of(nets.size))
            }
            "import_backup" -> {
                val uriStr = m["uri"].asStrOrNull() ?: return LuaValue.map("status" to LuaValue.Str("unreadable"))
                val password = m["password"].asStrOrNull()?.ifEmpty { null }
                val bytes =
                    runCatching {
                        context.contentResolver.openInputStream(uriStr.toUri())?.use {
                            ExtensionStore.readBounded(it, MAX_BACKUP_BYTES)
                        }
                    }.getOrNull() ?: return LuaValue.map("status" to LuaValue.Str("unreadable"))
                when (val decoded = WifiBackup.decode(bytes, password)) {
                    WifiBackup.Decoded.NeedsPassword -> LuaValue.map("status" to LuaValue.Str("needs_password"))
                    WifiBackup.Decoded.Failed -> LuaValue.map("status" to LuaValue.Str("unreadable"))
                    is WifiBackup.Decoded.Networks -> {
                        val added = runBlocking { WifiControl.importAll(decoded.networks) }
                        LuaValue.map(
                            "status" to LuaValue.Str("ok"),
                            "added" to LuaValue.of(added),
                            "total" to LuaValue.of(decoded.networks.size),
                        )
                    }
                }
            }
            else -> throw IllegalArgumentException("unknown wifi method: $method")
        }
    }

    private fun listNetworks(): LuaValue =
        when (val outcome = WifiPasswords.read()) {
            WifiPasswords.Outcome.NoServer -> LuaValue.map("status" to LuaValue.Str("no_shizuku"))
            WifiPasswords.Outcome.Failed -> LuaValue.map("status" to LuaValue.Str("failed"))
            is WifiPasswords.Outcome.Networks -> {
                val state = runBlocking { WifiControl.state() }
                LuaValue.map(
                    "status" to LuaValue.Str("ok"),
                    "wifi_enabled" to LuaValue.Bool(state?.enabled != false),
                    "connected" to (state?.connected?.let(LuaValue::Str) ?: LuaValue.Nil),
                    "networks" to
                        LuaValue.Array(
                            outcome.items.map { n ->
                                LuaValue.map(
                                    "ssid" to LuaValue.Str(n.ssid),
                                    "password" to LuaValue.Str(n.password),
                                    "security" to LuaValue.Str(n.security),
                                )
                            }
                        ),
                )
            }
        }

    private companion object {
        const val MAX_BACKUP_BYTES = 2 * 1024 * 1024
    }
}

package moe.shizuku.manager.ext.api

import android.content.Context
import androidx.core.net.toUri
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.ext.store.ExtensionStore
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.toolbox.wifipasswords.WifiBackup
import moe.shizuku.manager.toolbox.wifipasswords.WifiControl
import moe.shizuku.manager.toolbox.wifipasswords.WifiPasswords

private const val BACKUP_BYTES_MAX = 2 * 1024 * 1024
private const val SSID_LENGTH_MAX = 32
private const val PASSWORD_LENGTH_MAX = 128

/** What `cmd wifi` can join. */
private enum class Security(val label: String) {
    OPEN("Open"),
    OWE("OWE"),
    WEP("WEP"),
    WPA2("WPA2"),
    WPA3("WPA3"),
}

internal fun wifiApi(app: Context): ApiNamespace =
    apiNamespace("wifi") {
        on("status") {
            requireShizuku()
            val state =
                runBlocking { WifiControl.state() }
                    ?: refuse(ApiErrorCode.FAILED, "Android did not tell its Wi-Fi state")
            record("enabled" to state.enabled.lua(), "connected" to state.connected?.lua())
        }
        on("networks") {
            savedNetworks().pageOf(args.page(LIST_ROWS_MAX)) { network ->
                record(
                    "ssid" to network.ssid.lua(),
                    "password" to network.password.takeIf { it.isNotEmpty() }?.lua(),
                    "security" to network.security.lowercase().lua(),
                )
            }
        }
        on("connect") {
            val ssid = args.text("ssid", SSID_LENGTH_MAX)
            val security = args.choice("security", Security.entries) { it.name.lowercase() }
            val password = args.textOrNull("password", PASSWORD_LENGTH_MAX).orEmpty()
            requireShizuku()
            when (runBlocking { WifiControl.connect(ssid, security.label, password) }) {
                WifiControl.Join.CONNECTED -> LuaValue.Nil
                WifiControl.Join.RADIO_OFF -> refuse(ApiErrorCode.UNAVAILABLE, "Wi-Fi is off")
                WifiControl.Join.FAILED -> refuse(ApiErrorCode.FAILED, "could not join $ssid")
            }
        }
        on("forget") {
            val ssid = args.text("ssid", SSID_LENGTH_MAX)
            requireShizuku()
            runBlocking {
                val saved =
                    WifiControl.saved()?.firstOrNull { it.ssid == ssid }
                        ?: refuse(ApiErrorCode.NOT_FOUND, "$ssid is not saved")
                changed(WifiControl.forget(saved.id), "Android kept $ssid")
            }
        }
        on("forget_all") {
            requireShizuku()
            record("count" to runBlocking { WifiControl.forgetAll() }.lua())
        }
        on("backup_name") {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
            WifiBackup.fileName(args.backupFormat(), encrypted = args.flagOrNull("encrypted") == true, stamp).lua()
        }
        on("export_backup") {
            val uri = pickedUri("uri").toUri()
            val networks = savedNetworks().map { WifiBackup.Network(it.ssid, it.password, it.security) }
            val bytes = WifiBackup.encode(networks, args.backupFormat(), args.backupPassword())
            val sink = app.contentResolver.openOutputStream(uri) ?: throw IOException("the file cannot be written")
            sink.use { it.write(bytes) }
            record("count" to networks.size.lua())
        }
        on("import_backup") {
            val uri = pickedUri("uri").toUri()
            requireShizuku()
            val source = app.contentResolver.openInputStream(uri) ?: throw IOException("the file cannot be read")
            val bytes =
                source.use { ExtensionStore.readBounded(it, BACKUP_BYTES_MAX) }
                    ?: refuse(ApiErrorCode.TOO_LARGE, "a backup is at most ${BACKUP_BYTES_MAX / BYTES_PER_KIB} KiB")
            when (val decoded = WifiBackup.decode(bytes, args.backupPassword())) {
                WifiBackup.Decoded.NeedsPassword -> record("state" to "needs_password".lua())
                WifiBackup.Decoded.Failed ->
                    refuse(ApiErrorCode.UNSUPPORTED, "this is no backup, or the password is wrong")
                is WifiBackup.Decoded.Networks ->
                    record(
                        "state" to "imported".lua(),
                        "added" to runBlocking { WifiControl.importAll(decoded.networks) }.lua(),
                        "total" to decoded.networks.size.lua(),
                    )
            }
        }
    }

private fun savedNetworks(): List<WifiPasswords.SavedNetwork> =
    when (val outcome = WifiPasswords.read()) {
        is WifiPasswords.Outcome.Networks -> outcome.items
        WifiPasswords.Outcome.NoServer -> refuse(ApiErrorCode.UNAVAILABLE, "Shizuku is not running")
        WifiPasswords.Outcome.Failed -> refuse(ApiErrorCode.FAILED, "Android did not tell its networks")
    }

private fun ApiArgs.backupFormat(): WifiBackup.Format =
    if (flagOrNull("compressed") == true) WifiBackup.Format.COMPRESSED else WifiBackup.Format.PLAIN

private fun ApiArgs.backupPassword(): String? = textOrNull("password", PASSWORD_LENGTH_MAX)?.takeIf { it.isNotEmpty() }

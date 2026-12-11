package moe.shizuku.manager.ui.screen

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.net.Inet4Address
import java.net.NetworkInterface
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.start.StartConfigPolicy
import moe.shizuku.manager.start.hasPermission
import moe.shizuku.manager.start.hasWriteSecureSettings
import moe.shizuku.manager.start.labelRes
import moe.shizuku.manager.start.liveAdbTransports
import moe.shizuku.manager.start.localNetworkPermission
import moe.shizuku.manager.start.startMethodLabelRes
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.utils.EnvironmentUtils
import rikka.shizuku.Shizuku

/**
 * The state of the app and the service as `label: value` lines, for pasting into a report. Read fresh here, off the
 * main thread, rather than from the home screen's state, so it is one snapshot.
 */
internal fun buildDiagnostics(context: Context, input: DiagnosticsInput): String =
    (appLines(context) + serviceLines(context, input) + deviceLines(context, input)).joinToString("\n") { (label, value)
        ->
        "${context.getString(label)}: $value"
    }

internal class DiagnosticsInput(
    val running: Boolean,
    val uid: Int?,
    val method: ShizukuSettings.StartMethod,
    val hidingActive: Boolean,
    val batteryIgnored: Boolean,
)

private typealias DiagnosticsLine = Pair<Int, String>

internal fun formatServerApiVersion(version: Int, patchVersion: Int?, supportsTimedGrants: Boolean): String {
    val base = if (patchVersion != null) "$version.$patchVersion" else "$version"
    return if (supportsTimedGrants) "$base+timed-grants" else base
}

private fun Context.onOff(value: Boolean) = getString(if (value) R.string.on else R.string.off)

private fun appLines(context: Context): List<DiagnosticsLine> =
    listOf(
        R.string.diagnostics_app to
            "${context.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        R.string.android to "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
        R.string.device to "${Build.MANUFACTURER} ${Build.MODEL}",
    )

private fun serviceLines(context: Context, input: DiagnosticsInput): List<DiagnosticsLine> {
    val none = context.getString(R.string.status_value_none)
    // Binder calls all of these, and a dead service throws rather than answering.
    val apiVersion =
        if (input.running) {
            runCatching {
                    val server = Shizuku.requireServer()
                    formatServerApiVersion(
                        server.version,
                        server.patchVersion,
                        AuthorizationManager.serverSupportsTimedGrants(),
                    )
                }
                .getOrDefault("-")
        } else {
            "-"
        }
    val seContext =
        if (input.running) runCatching { Shizuku.requireServer().seLinuxContext }.getOrNull() ?: "-" else "-"
    val kind = StartConfigPolicy.serverKind(input.running)
    val startedWith = kind.labelRes()?.let(context::getString) ?: none
    val transport = if (kind == ADB) context.liveAdbTransports() else none
    val uidText =
        if (input.running && input.uid != null) {
            input.uid.toString() + (uidName(context, input.uid)?.let { " $it" } ?: "")
        } else {
            none
        }
    return listOf(
        R.string.service to context.getString(if (input.running) R.string.running else R.string.status_stopped_short),
        R.string.diagnostics_server_uid to uidText,
        R.string.diagnostics_server_api to apiVersion,
        R.string.diagnostics_server_context to seContext,
        R.string.diagnostics_started_with to startedWith,
        R.string.transport to transport,
        R.string.diagnostics_default to context.getString(startMethodLabelRes(input.method)),
    )
}

private fun deviceLines(context: Context, input: DiagnosticsInput): List<DiagnosticsLine> {
    fun yesNo(granted: Boolean) =
        context.getString(if (granted) R.string.diagnostics_granted else R.string.diagnostics_missing)

    // Null where the platform has no such permission, which is not the same answer as "not granted".
    val networkPermission = localNetworkPermission()
    val localNetwork =
        if (networkPermission == null) {
            context.getString(R.string.diagnostics_not_required)
        } else {
            yesNo(context.hasPermission(networkPermission))
        }
    val adbPort = EnvironmentUtils.getAdbTcpPort()
    return listOf(
        R.string.diagnostics_write_secure to yesNo(context.hasWriteSecureSettings()),
        R.string.wireless_debugging to context.onOff(EnvironmentUtils.isWirelessDebuggingEnabled()),
        R.string.tcp_port to if (adbPort > 0) adbPort.toString() else context.getString(R.string.diagnostics_closed),
        R.string.diagnostics_wifi to
            context.getString(
                if (EnvironmentUtils.isWifiConnected()) R.string.diagnostics_connected
                else R.string.diagnostics_not_connected
            ),
        R.string.diagnostics_local_ip to
            (currentLocalIp(context) ?: context.getString(R.string.diagnostics_unavailable)),
        R.string.diagnostics_local_network to localNetwork,
        R.string.battery_optimization to
            context.getString(
                if (input.batteryIgnored) R.string.diagnostics_battery_unrestricted
                else R.string.diagnostics_battery_optimized
            ),
        R.string.hiding to context.onOff(input.hidingActive),
    )
}

/** The non-loopback IPv4 address, preferring the active network. */
private fun currentLocalIp(context: Context): String? {
    val _ = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val linkProps = cm?.getLinkProperties(cm.activeNetwork)
        linkProps
            ?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
            ?.let {
                return it
            }
    }
    return runCatching {
            NetworkInterface.getNetworkInterfaces()
                ?.asSequence()
                ?.filter { it.isUp && !it.isLoopback }
                ?.flatMap { it.inetAddresses.asSequence() }
                ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
        }
        .getOrNull()
}

/** The shell user (2000) whichever wire the server came in on, so not "adb". */
private const val SHELL_UID = 2000

internal fun uidName(context: Context, uid: Int): String? =
    if (uid == SHELL_UID) {
        context.getString(R.string.uid_name_format, context.getString(R.string.uid_name_shell))
    } else {
        null
    }

@Composable
internal fun DiagnosticsCard(text: String, onCopy: () -> Unit) {
    SegmentedCard {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.size(44.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.MonitorHeart,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(16.dp))

                Text(
                    text = stringResource(R.string.diagnostics_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedButton(onClick = onCopy, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.diagnostics_copy))
            }
        }
    }
}

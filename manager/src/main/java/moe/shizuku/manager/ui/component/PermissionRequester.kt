package moe.shizuku.manager.ui.component

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import moe.shizuku.manager.R
import moe.shizuku.manager.start.isPermissionPermanentlyDenied
import moe.shizuku.manager.start.openAppSettings

@Stable
class PermissionRequester(
    val isStuck: (String) -> Boolean,
    val request: (String) -> Unit,
)

/**
 * Requests a runtime permission and redirects to App info once Android stops showing its rationale dialog.
 */
@Composable
fun rememberPermissionRequester(onResult: () -> Unit): PermissionRequester {
    val context = LocalContext.current
    val resources = LocalResources.current
    var askedPermission by remember { mutableStateOf<String?>(null) }
    var stuckPermissions by remember { mutableStateOf(emptySet<String>()) }

    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val asked = askedPermission
            askedPermission = null
            if (!granted && asked != null && context.isPermissionPermanentlyDenied(asked)) {
                stuckPermissions = stuckPermissions + asked
                Toast.makeText(context, resources.getString(R.string.permissions_open_settings_hint), Toast.LENGTH_LONG)
                    .show()
                context.openAppSettings()
            }
            onResult()
        }

    return remember(stuckPermissions) {
        PermissionRequester(
            isStuck = { it in stuckPermissions },
            request = { permission ->
                if (permission in stuckPermissions) {
                    context.openAppSettings()
                } else {
                    askedPermission = permission
                    launcher.launch(permission)
                }
            },
        )
    }
}

package moe.shizuku.manager.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.server.AccessState
import rikka.shizuku.server.UserKind

private class KindRow(@param:StringRes val title: Int, @param:StringRes val about: Int, val icon: ImageVector)

private fun rowOf(kind: UserKind): KindRow =
    when (kind) {
        UserKind.MAIN -> KindRow(R.string.users_main, R.string.users_main_about, Icons.Outlined.PhoneAndroid)
        UserKind.WORK_PROFILE -> KindRow(R.string.users_work, R.string.users_work_about, Icons.Outlined.VerifiedUser)
        UserKind.SECONDARY ->
            KindRow(R.string.users_secondary, R.string.users_secondary_about, Icons.Outlined.PhoneAndroid)
        UserKind.ISOLATED -> KindRow(R.string.users_isolated, R.string.users_isolated_about, Icons.Outlined.Lock)
    }

/** Which Android users and profiles have their apps served; the server keeps it, so it needs Shizuku running. */
@Composable
internal fun UsersSection() {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<AccessState?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    DisposableEffect(Unit) {
        val listener: (ShizukuStateMachine.State) -> Unit = { refresh++ }
        ShizukuStateMachine.addListener(listener)
        onDispose { ShizukuStateMachine.removeListener(listener) }
    }
    LaunchedEffect(refresh) { state = withContext(Dispatchers.IO) { AuthorizationManager.accessState() } }

    /** The switch moves with the tap and the read-back settles it. */
    fun serve(kind: UserKind, served: Boolean) {
        state = state?.let { it.copy(policy = it.policy.withServed(kind, served)) }
        scope.launch {
            state =
                withContext(Dispatchers.IO) {
                    val _ = AuthorizationManager.setUserKindServed(kind, served)
                    AuthorizationManager.accessState()
                }
        }
    }

    val current = state
    SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
        if (current == null) {
            item { SegmentedListItem(headlineContent = { Text(stringResource(R.string.users_need_shizuku)) }) }
        } else {
            UserKind.entries.forEach { kind ->
                val row = rowOf(kind)
                val here =
                    current.users.filter { it.kind == kind }.joinToString(", ") { it.name.ifBlank { "${it.id}" } }
                item {
                    SegmentedListItem(
                        centerSlots = true,
                        leadingContent = {
                            Icon(row.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        headlineContent = { Text(stringResource(row.title)) },
                        supportingContent = {
                            Text(
                                if (here.isEmpty()) stringResource(row.about)
                                else stringResource(R.string.users_on_this_phone, here)
                            )
                        },
                        switchState = current.policy.serves(kind),
                        // The phone's own user is always served.
                        switchEnabled = kind != UserKind.MAIN,
                        onSwitchChange = { serve(kind, it) },
                    )
                }
            }
        }
    }
}

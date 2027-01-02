package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.Manifest
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.authorization.RootGrants
import moe.shizuku.manager.authorization.confirmed
import moe.shizuku.manager.authorization.packagesByUid
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.ui.IconRegistry
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.start.chooseStartMethod
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.ErrorCard
import moe.shizuku.manager.ui.component.FeaturePlateIcon
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SectionHeader
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.users.InstalledPackages
import moe.shizuku.manager.utils.labelOrPackage
import rikka.shizuku.server.PowerLevel

/** Something that may use Shizuku over ADB, and may be allowed to use it as root. */
private sealed interface RootCandidate {
    val name: String

    data class App(override val name: String, val uid: Int, val info: PackageInfo, val packages: Set<String>) :
        RootCandidate

    data class Extension(
        override val name: String,
        val id: ExtensionId,
        val icon: String,
        val allowed: Set<Capability>,
    ) : RootCandidate
}

/** Blocking. The apps that are allowed over ADB: as the server has them, or without one as Android has them. */
private fun appsAllowedOverAdb(context: Context): List<PackageInfo> {
    val own = context.packageName
    val granted = AuthorizationManager.grantedAt(PowerLevel.ADB)
    val served = granted?.let { runCatching { AuthorizationManager.getPackages(listOf(own)) }.getOrNull() }
    if (granted != null && served != null) return served.filter { it.applicationInfo?.uid in granted }
    return context.packageManager.getPackagesHoldingPermissions(arrayOf(Manifest.permission.API_V23), 0).filter {
        it.packageName != own
    }
}

/** Blocking. Everything that may use Shizuku over ADB, and which of it may use it as root. */
private fun readCandidates(context: Context): Map<RootCandidate, Boolean> {
    val pm = context.packageManager
    val infos =
        confirmed(appsAllowedOverAdb(context), RootGrants.hasRootServer()) {
            InstalledPackages.local(context, it, flags = 0)
        }
    val rootUids = RootGrants.allowed(infos)
    val packages = infos.packagesByUid()
    val apps =
        infos
            .distinctBy { it.applicationInfo?.uid }
            .mapNotNull { info ->
                val app = info.applicationInfo ?: return@mapNotNull null
                // Not from the labels kept for the lists, which may be of what the server said.
                val name = app.labelOrPackage(pm).toString()
                RootCandidate.App(name, app.uid, info, packages[app.uid].orEmpty()) to (app.uid in rootUids)
            }
    val permissions = ExtensionHost.permissions(context)
    val extensions =
        ExtensionHost.store(context)
            .listEffective()
            .filter { it.enabled }
            .mapNotNull { extension ->
                val manifest = extension.manifest
                val allowed = permissions.listGrants(manifest.id, PermissionLevel.ADB).forGood()
                if (allowed.isEmpty()) return@mapNotNull null
                val asRoot = permissions.listGrants(manifest.id, PermissionLevel.ROOT).forGood()
                RootCandidate.Extension(manifest.name, manifest.id, manifest.icon, allowed) to
                    isShownAsRoot(allowed, asRoot)
            }
    return (apps + extensions).sortedBy { it.first.name.lowercase() }.toMap()
}

/** Also with a part of it: a switch that is off would hide that, and one left alone changes nothing. */
internal fun isShownAsRoot(allowed: Set<Capability>, asRoot: Set<Capability>): Boolean = allowed.any { it in asRoot }

private fun Map<Capability, ExtensionGrant>.forGood(): Set<Capability> =
    filterValues { it == ExtensionGrant.Permanent }.keys

/** Blocking. */
private fun RootCandidate.allowAsRoot(context: Context, allowed: Boolean) {
    when (this) {
        is RootCandidate.App -> RootGrants.set(uid, packages, allowed)
        is RootCandidate.Extension -> {
            val grant = if (allowed) ExtensionGrant.Permanent else ExtensionGrant.Denied
            val permissions = ExtensionHost.permissions(context)
            this.allowed.forEach { permissions.record(id, it, grant, PermissionLevel.ROOT) }
        }
    }
}

/** Shown when root is picked, not at every start: what it means, and who may use it. */
@Composable
fun RootAccessScreen(pick: RootPick, onBack: () -> Unit, onDone: () -> Unit = onBack) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var drop by remember { mutableStateOf(ShizukuSettings.getRootDrop()) }
    var before by remember { mutableStateOf<Map<RootCandidate, Boolean>?>(null) }
    var chosen by remember { mutableStateOf<Map<RootCandidate, Boolean>>(emptyMap()) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val read = withContext(Dispatchers.IO) { readCandidates(context) }
        chosen = read
        before = read
    }

    fun use() {
        // Dropped, no app gets root, so what was chosen for it stays as it was.
        val changed =
            if (drop) emptyMap() else chosen.filter { (candidate, allowed) -> before?.get(candidate) != allowed }
        saving = true
        scope.launch {
            val host = context as? ComponentActivity
            val allowed = changed.filterValues { it }.keys
            val mayAllow =
                when {
                    allowed.isEmpty() -> true
                    host == null -> false
                    allowed.any { it is RootCandidate.Extension } -> GrantAuthenticator.authenticateAlways(host)
                    else -> GrantAuthenticator.authenticate(host)
                }
            if (!mayAllow) {
                saving = false
                return@launch
            }
            withContext(Dispatchers.IO) {
                changed.forEach { (candidate, allowed) -> candidate.allowAsRoot(context, allowed) }
            }
            ShizukuSettings.setRootDrop(drop)
            if (pick.becomesMethod) chooseStartMethod(ShizukuSettings.StartMethod.ROOT)
            pick.starts?.let { trigger ->
                ShizukuReceiverStarter.start(
                    context,
                    forceStart = pick.becomesMethod,
                    userInitiated = true,
                    startMethod = ShizukuSettings.StartMethod.ROOT,
                    trigger = trigger,
                )
            }
            onDone()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenTopBar(
            BarTitle.Text(stringResource(R.string.root_access_title)),
            navigation = BarNavigation.Back(onBack),
        )
        ScrollingList(
            bottomPadding = 16.dp,
            modifier = Modifier.fillMaxWidth().weight(1f),
            spacing = 13.dp,
        ) {
            item {
                ErrorCard {
                    Text(
                        stringResource(R.string.root_access_warning),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            item {
                Text(
                    stringResource(R.string.root_access_allow_first),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            item {
                SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
                    item {
                        SegmentedListItem(
                            headlineContent = { Text(stringResource(R.string.root_drop)) },
                            supportingContent = { Text(stringResource(R.string.root_drop_summary)) },
                            centerSlots = true,
                            switchState = drop,
                            onSwitchChange = { drop = it },
                        )
                    }
                }
            }
            if (before == null) {
                item { LoadingMessage() }
            } else if (!drop && chosen.isNotEmpty()) {
                item { WhoMayUseRoot(chosen) { candidate, allowed -> chosen = chosen + (candidate to allowed) } }
            }
        }
        PillButton(
            onClick = ::use,
            enabled = before != null && !saving,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            Text(stringResource(if (pick.starts == null) R.string.root_access_use else R.string.root_access_title))
        }
    }
}

@Composable
private fun WhoMayUseRoot(chosen: Map<RootCandidate, Boolean>, onChange: (RootCandidate, Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(stringResource(R.string.level_root))
        Text(
            stringResource(R.string.root_access_who_summary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        SegmentedColumn(modifier = Modifier.fillMaxWidth()) {
            chosen.forEach { (candidate, allowed) ->
                item {
                    SegmentedListItem(
                        leadingContent = {
                            when (candidate) {
                                is RootCandidate.App -> AppIcon(candidate.info)
                                is RootCandidate.Extension -> FeaturePlateIcon(IconRegistry.resolve(candidate.icon))
                            }
                        },
                        headlineContent = { Text(candidate.name) },
                        supportingContent = (candidate as? RootCandidate.App)?.let { { Text(it.info.packageName) } },
                        centerSlots = true,
                        switchState = allowed,
                        onSwitchChange = { onChange(candidate, it) },
                    )
                }
            }
        }
    }
}

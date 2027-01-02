package moe.shizuku.manager.ext.store

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.authorization.GrantAuthenticator
import moe.shizuku.manager.ext.api.ApiContract
import moe.shizuku.manager.ext.api.needsToShow
import moe.shizuku.manager.ext.appmanager.AppManager
import moe.shizuku.manager.ext.auth.Confirmations
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.cap.RiskLevel
import moe.shizuku.manager.ext.cap.shownLabel
import moe.shizuku.manager.ext.cap.shownSummary
import moe.shizuku.manager.ext.foreground.WatchedApps
import moe.shizuku.manager.ext.introduction.TurnOnFirstDialog
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.review.ExtensionReviews
import moe.shizuku.manager.ext.runtime.UiNavRequest
import moe.shizuku.manager.ext.runtime.UiPermissionRequest
import moe.shizuku.manager.ext.runtime.UiPickerRequest
import moe.shizuku.manager.ext.settings.ListedSettings
import moe.shizuku.manager.ext.ui.IconRegistry
import moe.shizuku.manager.ext.ui.LuaExtensionScreen
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.manage.LabSwitch
import moe.shizuku.manager.toolbox.accessibility.ListedServices
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.ChipEmphasis
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** Host-side metadata for one installed Lua extension shown in Toolbox. */
class ExtensionToolboxItem(val extension: InstalledExtension) {
    val route: String = "ext:${extension.manifest.id.value}"
    val title: String = extension.manifest.name
    val icon = IconRegistry.resolve(extension.manifest.icon)

    fun isSupported(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < extension.manifest.minSdk) return false
        if (!extension.enabled) return true
        if (!extension.manifest.hooks.isSupported) return true
        return when (val res = ExtensionHost.callHook(extension, "is_supported")) {
            is LuaResult.Ok -> res.value.asBoolOrNull() ?: true
            is LuaResult.Err -> false
        }
    }

    fun isActive(): Boolean {
        if (!extension.enabled || !extension.manifest.hooks.isActive) return false
        return when (val res = ExtensionHost.callHook(extension, "is_active")) {
            is LuaResult.Ok -> res.value.asBoolOrNull() == true
            is LuaResult.Err -> false
        }
    }

    @Composable
    fun Screen(
        onBack: () -> Unit,
        onOpenAppDetail: (UserPackage) -> Unit = {},
        onOpenExtension: (ExtensionToolboxItem) -> Unit = {},
        sessions: ExtensionSessions = viewModel(),
        /** Given for one that is off and only looked at. */
        onTurnOn: (() -> Unit)? = null,
    ) {
        if (!extension.enabled && onTurnOn == null) {
            LaunchedEffect(Unit) { onBack() }
            return
        }
        var opened by remember { mutableIntStateOf(1) }
        val session = remember(extension.manifest.id, opened) { sessions.of(extension) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            when {
                !session.isClosed -> session.dispatchResume()
                // Updated or turned off elsewhere, while this page was in the background.
                ExtensionHost.isExtensionEnabled(extension.manifest.id.value) -> opened += 1
                else -> onBack()
            }
        }
        LifecycleStartEffect(session) {
            session.setShown(true)
            ShownExtensions.opened(extension.manifest.id)
            onStopOrDispose {
                session.setShown(false)
                ShownExtensions.closed(extension.manifest.id)
            }
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(session, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                ExtensionNews.of(extension.manifest.id).collect { session.dispatchNews() }
            }
        }
        val state by session.state.collectAsState()
        val pickerRequest by session.pickerRequest.collectAsState()
        val permissionRequest by session.permissionRequest.collectAsState()
        val navRequest by session.navRequest.collectAsState()
        LaunchedEffect(navRequest) {
            when (val req = navRequest) {
                null -> Unit
                is UiNavRequest.OpenAppDetail -> {
                    onOpenAppDetail(UserPackage(UserId(req.userId), req.packageName))
                    session.consumeNavRequest()
                }
                is UiNavRequest.OpenExtension -> {
                    ExtensionId.parse(req.extensionId)?.let(AppManager::inPlaceOf)?.let(ExtensionHost::find)?.let {
                        onOpenExtension(ExtensionToolboxItem(it))
                    }
                    session.consumeNavRequest()
                }
                UiNavRequest.Leave -> {
                    session.consumeNavRequest()
                    onBack()
                }
            }
        }
        val openDoc =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                session.completePicker(listOfNotNull(uri?.toString()))
            }
        val openMulti =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                session.completePicker(uris.map { it.toString() })
            }
        val createDoc =
            rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
                session.completePicker(listOfNotNull(uri?.toString()))
            }
        LaunchedEffect(pickerRequest) {
            val req = pickerRequest ?: return@LaunchedEffect
            if (!sessions.opensPicker(extension.manifest.id, req)) return@LaunchedEffect
            when (req) {
                is UiPickerRequest.OpenDocument -> openDoc.launch(req.mimeTypes.toTypedArray())
                is UiPickerRequest.OpenMultipleDocuments -> openMulti.launch(req.mimeTypes.toTypedArray())
                is UiPickerRequest.CreateDocument -> {
                    val intent =
                        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = req.mimeType
                            if (req.suggestedName.isNotBlank()) putExtra(Intent.EXTRA_TITLE, req.suggestedName)
                        }
                    createDoc.launch(intent)
                }
            }
        }
        LuaExtensionScreen(
            title = title,
            extension = extension.manifest.id,
            state = state,
            showsFile = { path -> extension.manifest.capabilities.containsAll(needsToShow(path)) },
            isPicked = session::isPicked,
            onBack = session::dispatchBack,
            onClick = session::dispatchClick,
            onLongClick = { id ->
                session.dispatch(LuaValue.map("type" to LuaValue.of("long_click"), "id" to LuaValue.of(id)))
            },
            onChange = session::dispatchChange,
            onWindow = session::dispatchWindow,
            onAppList = session::dispatchAppList,
        )
        permissionRequest?.let { req ->
            if (onTurnOn != null) {
                TurnOnFirstDialog(title, onTurnOn) { session.completePermission(req, ExtensionGrant.Denied) }
                return@let
            }
            key(req.number) {
                val activity = LocalActivity.current as? ComponentActivity
                val answering = rememberCoroutineScope()
                ExtensionPermissionDialog(
                    request = req,
                    onDecision = { grant ->
                        answering.launch {
                            if (mayGrant(activity, req.level, grant)) session.completePermission(req, grant)
                        }
                    },
                )
            }
        }
        ExtensionReviews.Dialog(extension.manifest.id, title)
        Confirmations.Prompt(extension.manifest.id, title)
    }
}

/** Root is only given by the phone's owner. Without their confirmation the question stays open. */
internal suspend fun mayGrant(activity: ComponentActivity?, level: PermissionLevel, grant: ExtensionGrant): Boolean =
    level != PermissionLevel.ROOT ||
        grant is ExtensionGrant.Denied ||
        (activity != null && GrantAuthenticator.authenticateAlways(activity))

@Composable
internal fun ExtensionPermissionDialog(
    request: UiPermissionRequest,
    onDecision: (ExtensionGrant) -> Unit,
) {
    val (riskLabel, emphasis) =
        when (request.capability.risk) {
            RiskLevel.HIGH -> stringResource(R.string.ext_risk_high) to ChipEmphasis.WARN
            RiskLevel.ELEVATED -> stringResource(R.string.ext_risk_elevated) to ChipEmphasis.SOFT
            RiskLevel.STANDARD -> stringResource(R.string.ext_risk_standard) to ChipEmphasis.NONE
        }
    AppAlertDialog(
        onDismissRequest = { onDecision(ExtensionGrant.Denied) },
        title = {
            val title =
                if (request.level == PermissionLevel.ROOT) R.string.ext_perm_title_root else R.string.ext_perm_title
            Text(stringResource(title, request.extensionName))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        request.capability.shownLabel(),
                        Modifier.weight(1f).padding(end = 8.dp),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    StatusChip(riskLabel, emphasis = emphasis)
                }
                Text(request.capability.shownSummary(), style = MaterialTheme.typography.bodyMedium)
                remember(request) { ExtensionHost.find(request.extensionId)?.manifest }
                    ?.let { manifest ->
                        ListedFor(
                            request.capability,
                            manifest,
                            Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                        )
                    }
                Text(
                    stringResource(R.string.ext_perm_action, requestedCall(request)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PillButton(
                    onClick = { onDecision(ExtensionGrant.Permanent) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.grant_dialog_button_allow_always))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (requestedCall(request) !in LASTING_CALLS) {
                        PillButtonQuiet(
                            onClick = { onDecision(ExtensionGrant.Once) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.grant_dialog_button_allow_once))
                        }
                    }
                    if (requestedCall(request) !in PERMANENT_CALLS) {
                        PillButtonQuiet(
                            onClick = {
                                onDecision(
                                    ExtensionGrant.Timed(
                                        System.currentTimeMillis() + ExtensionPermissions.FIVE_MINUTES_MS
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.grant_dialog_button_allow_5m))
                        }
                    }
                }
                PillButtonQuiet(
                    onClick = { onDecision(ExtensionGrant.Denied) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.deny))
                }
            }
        },
    )
}

/** What these start ends with the permission, which so has to last. */
private val PERMANENT_CALLS = setOf("access.start", "trial.start")

/** What these start goes on after the call, so allowing one call allows nothing. */
private val LASTING_CALLS =
    setOf(
        "access.start",
        "accessibility.keep_on",
        "accessibility.keep_any_on",
        "foreground.set",
        "foreground.set_any",
        "lockdown.check",
        "lockdown.start",
        "settings.watch",
        "settings.watch_any",
        "trial.start",
    )

/** What the manifest lists for [capability], when that is a permission for listed things only. */
@Composable
internal fun ListedFor(capability: Capability, manifest: ExtensionManifest, modifier: Modifier = Modifier) {
    when (capability) {
        Capability.ACCESSIBILITY -> ListedServices(manifest.accessibilityServices, modifier)
        Capability.FOREGROUND -> WatchedApps(manifest.watchedApps, modifier)
        Capability.SETTINGS -> ListedSettings(manifest.settings, modifier)
        else -> Unit
    }
}

/** [LabSwitch] adapter delegating Quick Settings tile & widget calls to an extension's Lua hooks. */
class ExtensionLabSwitch(
    private val extensionId: moe.shizuku.manager.ext.manifest.ExtensionId,
    iconName: String,
    override val label: Int,
) : LabSwitch {
    override val image = IconRegistry.resolve(iconName)

    override fun isOn(): Boolean? =
        when (val res = ExtensionHost.callHookById(extensionId, "switch_is_on")) {
            is LuaResult.Ok -> res.value.asBoolOrNull()
            is LuaResult.Err -> null
        }

    override fun apply(context: Context, on: Boolean): Boolean? =
        when (val res = ExtensionHost.callHookById(extensionId, "switch_apply", LuaValue.Bool(on), context)) {
            is LuaResult.Ok -> res.value.asBoolOrNull()
            is LuaResult.Err -> null
        }
}

/** A call of the public API is named whole already, as in `files.list`; an older one needs its capability. */
private fun requestedCall(request: UiPermissionRequest): String =
    if (request.method in ApiContract.methods) request.method else "${request.capability.id}.${request.method}"

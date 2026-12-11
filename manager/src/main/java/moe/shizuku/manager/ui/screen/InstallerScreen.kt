package moe.shizuku.manager.ui.screen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.files.PrivilegedFiles
import moe.shizuku.manager.install.AppInstall
import moe.shizuku.manager.install.PackageInspect
import moe.shizuku.manager.ui.component.DetailTopBar
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.televisionTextInput

/** Where a package may be put, as `pm` numbers it. */
private val Locations =
    listOf(
        0 to R.string.automatic,
        1 to R.string.install_location_internal,
        2 to R.string.install_location_shared,
    )

/** Spelled as `pm` spells them: that is what shows in the log. */
private val DexoptFilters =
    listOf(
        R.string.install_dexopt_default to "",
        R.string.install_dexopt_verify to "verify",
        R.string.install_dexopt_quicken to "quicken",
        R.string.install_dexopt_speed_profile to "speed-profile",
        R.string.install_dexopt_speed to "speed",
        R.string.install_dexopt_everything to "everything",
    )

/** Who it is installed for. `all` is also what puts it on a work profile. */
private val Users =
    listOf(
        "current" to R.string.install_user_current,
        "all" to R.string.install_user_all,
    )

private val InstallSources: List<Pair<Int, String?>> =
    listOf(
        R.string.install_source_none to null,
        R.string.install_source_play_store to "com.android.vending",
        R.string.shell to "com.android.shell",
        R.string.install_source_google_package_installer to "com.google.android.packageinstaller",
        R.string.install_source_aosp_package_installer to "com.android.packageinstaller",
    )

private class OptionSwitch(
    @param:StringRes val label: Int,
    @param:StringRes val description: Int,
    val flag: String,
    val isOn: (AppInstall.Options) -> Boolean,
    val set: (AppInstall.Options, Boolean) -> AppInstall.Options,
    /** The first release `pm` has the flag on, where that is later than this app's minimum. */
    val sinceSdk: Int? = null,
)

private val OptionSwitches =
    listOf(
        OptionSwitch(
            label = R.string.install_replace,
            description = R.string.install_replace_desc,
            flag = "-r",
            isOn = { it.replace },
            set = { options, on -> options.copy(replace = on) },
        ),
        OptionSwitch(
            label = R.string.install_downgrade,
            description = R.string.install_downgrade_desc,
            flag = "-d",
            isOn = { it.downgrade },
            set = { options, on -> options.copy(downgrade = on) },
        ),
        OptionSwitch(
            label = R.string.install_grant_all,
            description = R.string.install_grant_all_desc,
            flag = "-g",
            isOn = { it.grantAll },
            set = { options, on -> options.copy(grantAll = on) },
        ),
        OptionSwitch(
            label = R.string.install_allow_test,
            description = R.string.install_allow_test_desc,
            flag = "-t",
            isOn = { it.allowTest },
            set = { options, on -> options.copy(allowTest = on) },
        ),
        OptionSwitch(
            label = R.string.install_keep_running,
            description = R.string.install_keep_running_desc,
            flag = "--dont-kill",
            isOn = { it.keepRunning },
            set = { options, on -> options.copy(keepRunning = on) },
        ),
        OptionSwitch(
            label = R.string.install_skip_verification,
            description = R.string.install_skip_verification_desc,
            flag = "--skip-verification",
            isOn = { it.skipVerification },
            set = { options, on -> options.copy(skipVerification = on) },
        ),
        OptionSwitch(
            label = R.string.install_bypass_sdk,
            description = R.string.install_bypass_sdk_desc,
            flag = "--bypass-low-target-sdk-block",
            isOn = { it.bypassLowTargetSdk },
            set = { options, on -> options.copy(bypassLowTargetSdk = on) },
            sinceSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        ),
        OptionSwitch(
            label = R.string.install_instant,
            description = R.string.install_instant_desc,
            flag = "--instant",
            isOn = { it.instant },
            set = { options, on -> options.copy(instant = on) },
        ),
        OptionSwitch(
            label = R.string.install_rollback,
            description = R.string.install_rollback_desc,
            flag = "--enable-rollback",
            isOn = { it.rollback },
            set = { options, on -> options.copy(rollback = on) },
        ),
        OptionSwitch(
            label = R.string.install_ignore_dexopt,
            description = R.string.install_ignore_dexopt_desc,
            flag = "--ignore-dexopt-profile",
            isOn = { it.ignoreDexoptProfile },
            set = { options, on -> options.copy(ignoreDexoptProfile = on) },
        ),
    )

private class InstallerState(path: String?, private val context: Context, private val scope: CoroutineScope) {
    var target by mutableStateOf(path)
    // The copy of a picked file; it outlives the install, so it can be installed again, and goes with the screen.
    var staged by mutableStateOf<String?>(null)
    var options by mutableStateOf(AppInstall.Options())
    var sourceMenu by mutableStateOf(false)
    // As started, so a switch moved afterwards does not rewrite the report.
    var lastOptions by mutableStateOf<AppInstall.Options?>(null)
    var running by mutableStateOf(false)
    var output by mutableStateOf("")
    var result by mutableStateOf<AppInstall.Outcome?>(null)

    var details by mutableStateOf<PackageInspect.Details?>(null)
    var installed by mutableStateOf<PackageInspect.Installed?>(null)
    var reading by mutableStateOf(false)
    var unreadable by mutableStateOf(false)

    suspend fun inspect(file: String?) {
        details = null
        installed = null
        unreadable = false
        if (file == null) return
        reading = true
        val read = withContext(Dispatchers.IO) { PackageInspect.read(context, file) }
        val there = read?.let { withContext(Dispatchers.IO) { PackageInspect.installed(it.packageName) } }
        reading = false
        details = read
        installed = there
        unreadable = read == null
    }

    fun install(file: String) {
        scope.launch {
            running = true
            output = ""
            result = null
            lastOptions = options
            val (outcome, text) =
                withContext(Dispatchers.IO) {
                    var collected = ""
                    AppInstall.install(file, options) { collected += it } to collected
                }
            output = text
            result = outcome
            running = false
        }
    }

    fun choose(uri: Uri) {
        scope.launch {
            running = true
            output = ""
            result = null

            // The shell needs a path, and a picked file only has a uri.
            val copied = withContext(Dispatchers.IO) { stage(context, uri) }
            running = false
            if (copied == null) {
                result = AppInstall.Outcome.Failed(context.getString(R.string.install_could_not_read))
                return@launch
            }

            val previous = staged
            if (previous != null && previous != copied) {
                withContext(Dispatchers.IO) { runCatching { PrivilegedFiles.delete(previous) } }
            }

            // Chosen, not installed: picking and installing are two decisions.
            staged = copied
            target = copied
        }
    }
}

/**
 * A form that becomes one `pm install` command line (see [AppInstall]), and its output, which says why an install
 * failed. [path] is a file already on disk; with none, the screen asks for one and stages a copy the shell can read.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun InstallerScreen(path: String?, bottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(path) { InstallerState(path, context, scope) }

    LaunchedEffect(state.target) { state.inspect(state.target) }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(state::choose)
        }

    DisposableEffect(Unit) {
        onDispose {
            val leftover = state.staged
            if (leftover != null) {
                // Not the screen's scope: it is cancelled on the way out, exactly when this runs.
                Thread {
                        val _ = runCatching { PrivilegedFiles.delete(leftover) }
                    }
                    .start()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        DetailTopBar(stringResource(R.string.tab_install), onBack)

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 4.dp,
                    end = 16.dp,
                    bottom = bottomPadding,
                ),
            spacing = 13.dp,
        ) {
            item { FileCard(state.target, state.running, onChoose = { picker.launch(arrayOf("*/*")) }) }

            if (state.target != null) {
                item { PackageDetailsCard(state.details, state.installed, state.reading, state.unreadable) }
            }

            item { SwitchesCard(state) }
            item { ChoicesCard(state) }
            item { SourceCard(state) }

            item {
                PillButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.target != null && !state.running,
                    onClick = { state.target?.let(state::install) },
                ) {
                    Text(stringResource(R.string.install))
                }
            }

            if (state.running) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator()
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(stringResource(R.string.install_running))
                    }
                }
            }

            if (state.result != null || state.output.isNotEmpty()) {
                item { ResultCard(state) }
            }
        }
    }
}

@Composable
private fun FileCard(target: String?, running: Boolean, onChoose: () -> Unit) {
    SegmentedCard {
        SegmentedListItem(
            headlineContent = {
                Text(
                    target?.substringAfterLast('/') ?: stringResource(R.string.install_no_file),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    target ?: stringResource(R.string.install_choose_hint),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                PillButton(enabled = !running, onClick = onChoose) { Text(stringResource(R.string.install_choose)) }
            },
            centerSlots = true,
        )
    }
}

@Composable
private fun SwitchesCard(state: InstallerState) {
    SegmentedCard {
        SegmentedColumn {
            OptionSwitches.forEach { switch ->
                Toggle(switch.label, switch.description, switch.isOn(state.options)) {
                    state.options = switch.set(state.options, it)
                }
            }
        }
    }
}

@Composable
private fun ChoicesCard(state: InstallerState) {
    val options = state.options
    SegmentedCard {
        SegmentedColumn {
            Choice(
                R.string.install_user,
                stringResource(Users.first { it.first == options.user }.second),
                Users.map { (value, label) -> stringResource(label) to value },
            ) {
                state.options = state.options.copy(user = it)
            }
            Choice(
                R.string.install_location,
                stringResource(Locations.first { it.first == options.location }.second),
                Locations.map { (value, label) -> stringResource(label) to value.toString() },
            ) {
                state.options = state.options.copy(location = it.toIntOrNull() ?: 0)
            }
            Choice(
                R.string.install_dexopt,
                options.dexoptFilter ?: stringResource(R.string.install_dexopt_default),
                DexoptFilters.map { (label, value) -> stringResource(label) to value },
            ) {
                state.options = state.options.copy(dexoptFilter = it.ifBlank { null })
            }
        }
    }
}

@Composable
private fun SourceCard(state: InstallerState) {
    SegmentedCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = state.options.installerPackage.orEmpty(),
                    onValueChange = { entered ->
                        state.options = state.options.copy(installerPackage = entered.ifBlank { null })
                    },
                    label = { Text(stringResource(R.string.install_spoof_source)) },
                    supportingText = { Text(stringResource(R.string.install_spoof_source_desc)) },
                    trailingIcon = {
                        IconAction(
                            Icons.Outlined.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.install_source_presets),
                        ) {
                            state.sourceMenu = true
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().televisionTextInput(OutlinedTextFieldDefaults.shape),
                )
                DropdownMenu(
                    expanded = state.sourceMenu,
                    onDismissRequest = { state.sourceMenu = false },
                ) {
                    InstallSources.forEach { (label, packageName) ->
                        MenuItem(
                            stringResource(label),
                            onClick = {
                                state.options = state.options.copy(installerPackage = packageName)
                                state.sourceMenu = false
                            },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = state.options.referrer.orEmpty(),
                onValueChange = { entered -> state.options = state.options.copy(referrer = entered.ifBlank { null }) },
                label = { Text(stringResource(R.string.install_referrer)) },
                supportingText = { Text(stringResource(R.string.install_referrer_desc)) },
                singleLine = true,
                modifier =
                    Modifier.fillMaxWidth().padding(top = 12.dp).televisionTextInput(OutlinedTextFieldDefaults.shape),
            )
        }
    }
}

@Composable
private fun ResultCard(state: InstallerState) {
    val context = LocalContext.current
    // Keyed on the details too: the outcome and the package name can arrive in either order.
    val openIntent =
        remember(state.result, state.details) {
            (state.result as? Done)?.let {
                state.details?.packageName?.let { packageName -> launcherIntent(context, packageName) }
            }
        }
    SegmentedCard {
        Column(modifier = Modifier.padding(16.dp)) {
            state.result?.let { outcome ->
                Text(
                    text =
                        when (outcome) {
                            is Done -> stringResource(R.string.install_done)
                            is Failed -> stringResource(R.string.install_failed, outcome.message)
                        },
                    style = MaterialTheme.typography.titleSmall,
                    color =
                        when (outcome) {
                            is Done -> MaterialTheme.colorScheme.primary
                            is Failed -> MaterialTheme.colorScheme.error
                        },
                )

                if (openIntent != null) {
                    PillButton(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        onClick = {
                            runCatching { context.startActivity(openIntent) }
                                .onFailure {
                                    Toast.makeText(context, R.string.install_open_failed, Toast.LENGTH_SHORT).show()
                                }
                        },
                    ) {
                        Text(stringResource(R.string.install_open))
                    }
                }

                AppliedRows(appliedRows(state.lastOptions, outcome.flags))
            }

            val rest = detail(state.output)
            if (rest.isNotEmpty()) {
                Text(
                    text = rest,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier =
                        Modifier.padding(top = 10.dp).heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

@Composable
private fun AppliedRows(rows: List<AppliedRow>) {
    if (rows.isEmpty()) return
    Text(
        text = stringResource(R.string.install_options_heading),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp),
    )
    rows.forEach { row ->
        Row(
            modifier = Modifier.padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (row.applied) Icons.Outlined.CheckCircle else Icons.Outlined.RemoveCircleOutline,
                contentDescription = null,
                tint =
                    if (row.applied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.bodySmall,
                )
                row.note?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PackageDetailsCard(
    details: PackageInspect.Details?,
    installed: PackageInspect.Installed?,
    reading: Boolean,
    unreadable: Boolean,
) {
    var permissionsOpen by remember { mutableStateOf(false) }

    SegmentedCard {
        SegmentedColumn {
            when {
                reading ->
                    item {
                        SegmentedListItem(
                            headlineContent = { Text(stringResource(R.string.install_details_reading)) },
                            leadingContent = { LoadingIndicator() },
                            centerSlots = true,
                        )
                    }

                unreadable ->
                    item {
                        SegmentedListItem(
                            headlineContent = {
                                Text(stringResource(R.string.install_details_unreadable))
                            },
                            centerSlots = true,
                        )
                    }

                details != null -> {
                    item {
                        SegmentedListItem(
                            headlineContent = { Text(PackageInspect.title(details, "")) },
                            supportingContent = { Text(details.packageName) },
                            leadingContent = {
                                Icon(
                                    Icons.Outlined.Android,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                            centerSlots = true,
                        )
                    }
                    item {
                        Detail(
                            stringResource(R.string.version),
                            "${details.versionName ?: "-"}  (${details.versionCode})",
                        )
                    }
                    item {
                        val android = PackageInspect.androidName(details.targetSdk)
                        Detail(
                            stringResource(R.string.target_sdk),
                            if (android.isEmpty()) {
                                details.targetSdk.toString()
                            } else {
                                "${details.targetSdk}  \u00b7  Android $android"
                            },
                        )
                    }
                    item { InstalledRow(details, installed) }
                    item {
                        SegmentedListItem(
                            headlineContent = {
                                Text(
                                    stringResource(
                                        R.string.install_details_permissions,
                                        details.permissions.size,
                                    )
                                )
                            },
                            supportingContent = {
                                if (!permissionsOpen) Text(permissionPreview(details.permissions))
                            },
                            trailingContent = {
                                Icon(
                                    if (permissionsOpen) Icons.Outlined.KeyboardArrowUp
                                    else Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = null,
                                )
                            },
                            onClick = { permissionsOpen = !permissionsOpen },
                            centerSlots = true,
                        )
                    }
                    if (permissionsOpen) {
                        details.permissions.forEach { permission ->
                            item {
                                Text(
                                    text = permission,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, top = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledRow(details: PackageInspect.Details, installed: PackageInspect.Installed?) {
    val installedVersion = installed?.versionName ?: installed?.versionCode?.toString()
    val comparison =
        when {
            installed == null -> stringResource(R.string.install_details_not_installed_note)

            details.versionCode > 0 && installed.versionCode != null && details.versionCode > installed.versionCode ->
                stringResource(R.string.install_details_update)

            details.versionCode > 0 && installed.versionCode != null && details.versionCode < installed.versionCode ->
                stringResource(
                    R.string.install_details_downgrade,
                    installedVersion.orEmpty(),
                )

            else -> stringResource(R.string.install_details_same)
        }

    SegmentedListItem(
        headlineContent = { Text(stringResource(R.string.installed)) },
        supportingContent = { Text(comparison) },
        trailingContent = {
            Text(
                installedVersion ?: stringResource(R.string.install_details_not_installed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        centerSlots = true,
    )
}

private const val PREVIEW_PERMISSIONS = 3

private fun permissionPreview(permissions: List<String>): String {
    if (permissions.isEmpty()) return ""
    val named = permissions.take(PREVIEW_PERMISSIONS).joinToString("\n") { it.substringAfterLast('.') }
    return if (permissions.size > PREVIEW_PERMISSIONS) "$named\n\u2026" else named
}

@Composable
private fun Detail(label: String, value: String) {
    SegmentedListItem(
        headlineContent = { Text(label) },
        trailingContent = {
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        centerSlots = true,
    )
}

@Composable
private fun Toggle(@StringRes label: Int, @StringRes description: Int, checked: Boolean, onChecked: (Boolean) -> Unit) {
    SegmentedListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = { Text(stringResource(description)) },
        switchState = checked,
        onClick = { onChecked(!checked) },
    )
}

@Composable
private fun Choice(
    @StringRes label: Int,
    current: String,
    choices: List<Pair<String, String>>,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }

    SegmentedListItem(
        headlineContent = { Text(stringResource(label)) },
        supportingContent = { Text(current) },
        trailingContent = { Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null) },
        onClick = { open = true },
        centerSlots = true,
    )

    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        choices.forEach { (text, value) ->
            MenuItem(
                text,
                onClick = {
                    open = false
                    onPick(value)
                },
            )
        }
    }
}

private data class AppliedRow(val label: String, val applied: Boolean, val note: String?)

/**
 * Built from the options, not the flags, so a switch that did nothing shows as not applied rather than vanishing. No
 * options means the install never reached a command.
 */
@Composable
private fun appliedRows(options: AppInstall.Options?, flags: List<String>): List<AppliedRow> {
    if (options == null) return emptyList()

    val unsupported = stringResource(R.string.install_option_unsupported)
    fun row(text: String, flag: String) = AppliedRow(text, flag in flags, null)
    return buildList {
        OptionSwitches.filter { it.isOn(options) }
            .forEach { switch ->
                val exists = switch.sinceSdk == null || Build.VERSION.SDK_INT >= switch.sinceSdk
                add(AppliedRow(stringResource(switch.label), switch.flag in flags, if (exists) null else unsupported))
            }
        options.dexoptFilter?.let {
            add(row(stringResource(R.string.install_dexopt) + ": $it", "--dexopt-compiler-filter"))
        }
        options.referrer?.let { add(row(stringResource(R.string.install_referrer) + ": $it", "--referrer")) }
        val user = Users.firstOrNull { it.first == options.user }?.second ?: R.string.install_user_current
        add(row(stringResource(R.string.install_user) + ": " + stringResource(user), "--user"))
        if (options.location in 1..2) {
            val location = Locations.firstOrNull { it.first == options.location }?.second ?: R.string.automatic
            add(row(stringResource(R.string.install_location) + ": " + stringResource(location), "--install-location"))
        }
        options.installerPackage?.let { add(row(stringResource(R.string.install_spoof_source) + ": $it", "-i")) }
    }
}

/** `pm`'s output without its first "Success"/"Failure" line, which the card already states. */
private fun detail(output: String): String =
    output
        .lineSequence()
        .map { it.trim() }
        .filterNot { it.startsWith("Success") || it.startsWith("Failure") }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

/** `getLaunchIntentForPackage` ignores [Intent.CATEGORY_LEANBACK_LAUNCHER], which a TV app may declare alone. */
private fun launcherIntent(context: Context, packageName: String): Intent? =
    runCatching {
            context.packageManager.getLaunchIntentForPackage(packageName)
                ?: context.packageManager
                    .queryIntentActivities(
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                            .setPackage(packageName),
                        0,
                    )
                    .firstOrNull()
                    ?.let { activity ->
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                            .setComponent(
                                ComponentName(
                                    activity.activityInfo.packageName,
                                    activity.activityInfo.name,
                                )
                            )
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
        }
        .getOrNull()

/** Copies a picked file to where the shell can read it; null when it could not be read. */
internal suspend fun stage(context: Context, uri: Uri): String? =
    runCatching {
            val name = displayName(context, uri) ?: "package.apk"

            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { source -> AppInstall.stage(source, name) }
        }
        .getOrNull()

private fun displayName(context: Context, uri: Uri): String? =
    runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }
        }
        .getOrNull()

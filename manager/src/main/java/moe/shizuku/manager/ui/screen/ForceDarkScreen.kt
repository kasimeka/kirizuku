package moe.shizuku.manager.ui.screen

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.manage.ForceDark
import moe.shizuku.manager.manage.ForceDarkHold
import moe.shizuku.manager.manage.InstalledPackages
import moe.shizuku.manager.service.HidingWatchService
import moe.shizuku.manager.ui.component.AppFilterChip
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.AppRowLine
import moe.shizuku.manager.ui.component.AppStatusChips
import moe.shizuku.manager.ui.component.BackButton
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.FilterRow
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SearchToggleButton
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.TitleWithSubtitle
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.rowKey
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.utils.ShizukuStateMachine

@Stable
private class ForceDarkState(private val context: Context, private val scope: CoroutineScope) {
    var apps by mutableStateOf<List<PackageInfo>>(emptyList())
    var forced by mutableStateOf<Set<String>>(emptySet())
    var loading by mutableStateOf(true)
    var query by mutableStateOf("")
    var searchOpen by mutableStateOf(false)
    var showOnlyForced by mutableStateOf(false)
    var version by mutableIntStateOf(0)
    var running by mutableStateOf(ShizukuStateMachine.isRunning())
    var gateOn by mutableStateOf(ForceDark.isEnabled())
    var systemTheme by mutableStateOf(ForceDark.usesSystemTheme())
    var justToggled by mutableStateOf<String?>(null)

    fun openSearch(open: Boolean) {
        searchOpen = open
        if (!open) query = ""
    }

    suspend fun load() {
        loading = true
        apps = withContext(Dispatchers.IO) { launchableApps(context) }
        forced = withContext(Dispatchers.IO) { ForceDark.apps() }
        running = ShizukuStateMachine.isRunning()
        gateOn = ForceDark.isEnabled()
        systemTheme = ForceDark.usesSystemTheme()
        // The watch may have stood down while Shizuku was away.
        if (ForceDark.hasWorkToDo()) {
            withContext(Dispatchers.IO) { HidingWatchService.refresh(context) }
        }
        loading = false
    }

    /** Closes the app too: the switches are read at launch, so a running app keeps the old answer. */
    fun toggle(packageName: String, wanted: Boolean) {
        forced = if (wanted) forced + packageName else forced - packageName
        justToggled = packageName
        val restart = running
        scope.launch {
            withContext(Dispatchers.IO) {
                ForceDark.setForced(packageName, wanted)
                if (restart) {
                    ForceDark.restart(packageName)
                    HidingWatchService.refresh(context)
                }
            }
        }
    }

    fun applyGate(checked: Boolean) {
        gateOn = checked
        scope.launch {
            withContext(Dispatchers.IO) {
                ForceDark.setEnabled(checked)
                // Restores the switches whether or not this app holds them.
                if (!checked) ForceDarkHold.restoreAlways()
                HidingWatchService.refresh(context)
            }
            version++
        }
    }

    fun applySystemTheme(checked: Boolean) {
        systemTheme = checked
        scope.launch {
            withContext(Dispatchers.IO) {
                ForceDark.setUsesSystemTheme(checked)
                if (!checked) ForceDarkHold.restoreAlways()
                HidingWatchService.refresh(context)
            }
        }
    }
}

/** Only launchable apps: force dark matters for an app somebody sits in front of. */
internal fun launchableApps(context: Context): List<PackageInfo> {
    val pm = context.packageManager
    val all = InstalledPackages.all(context, 0)
    val launchable = InstalledPackages.launchable()
    return if (launchable != null) {
        all.filter { it.packageName in launchable }
    } else {
        all.filter { runCatching { pm.getLaunchIntentForPackage(it.packageName) != null }.getOrDefault(false) }
    }
}

/** Stable sorts: the chosen order, then (unless kept in place) the apps already forced. */
private fun ForceDarkState.shownApps(sort: AppSortState, pm: PackageManager): List<PackageInfo> {
    val byState = if (showOnlyForced) apps.filter { it.packageName in forced } else apps
    val trimmed = query.trim()
    val searched =
        if (trimmed.isBlank()) {
            byState
        } else {
            byState.filter {
                appLabel(pm, it).contains(trimmed, ignoreCase = true) ||
                    it.packageName.contains(trimmed, ignoreCase = true)
            }
        }
    val ordered = searched.sortedForDisplay(sort.order) { appLabel(pm, it) }
    return if (sort.keepInPlace) ordered else ordered.sortedBy { it.packageName !in forced }
}

/** One switch per launchable app; toggling closes the app, which sits behind this screen. */
@Composable
fun ForceDarkScreen(bottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val pm = context.packageManager
    val scope = rememberCoroutineScope()
    val state = remember { ForceDarkState(context, scope) }
    val sort = rememberAppSort("FORCE_DARK")

    LaunchedEffect(state.version) { state.load() }

    val shown =
        remember(state.apps, state.forced, state.query, state.showOnlyForced, sort.order, sort.keepInPlace) {
            state.shownApps(sort, pm)
        }

    Column(modifier = Modifier.fillMaxSize()) {
        ForceDarkTopBar(state, sort, onBack)

        SegmentedCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            ListItem(
                headlineContent = { Text(stringResource(R.string.force_dark_system_theme)) },
                trailingContent = {
                    ExpressiveSwitch(checked = state.systemTheme, onCheckedChange = state::applySystemTheme)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }

        val contentAlpha = if (state.gateOn) 1f else GATE_OFF_ALPHA

        ForceDarkFilters(state, contentAlpha)
        ForceDarkSearch(state, contentAlpha)

        ScrollingList(
            bottomPadding = bottomPadding,
            modifier = Modifier.fillMaxSize().alpha(contentAlpha),
            overlay = {
                if (state.loading) {
                    LoadingMessage()
                } else if (shown.isEmpty()) {
                    EmptyMessage(
                        stringResource(
                            when {
                                !state.running -> R.string.apps_needs_shizuku
                                state.query.isNotBlank() -> R.string.apps_no_match
                                state.showOnlyForced -> R.string.force_dark_empty
                                else -> R.string.apps_empty
                            }
                        )
                    )
                }
            },
        ) {
            items(shown, key = { it.rowKey() }) { pi -> ForceDarkRow(state, pi) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ForceDarkTopBar(state: ForceDarkState, sort: AppSortState, onBack: () -> Unit) {
    val watch = LocalWatch.current
    TopAppBar(
        title = {
            TitleWithSubtitle(
                stringResource(R.string.tab_force_dark),
                if (!state.gateOn) {
                    stringResource(if (watch) R.string.off else R.string.force_dark_gate_disabled)
                } else {
                    stringResource(R.string.force_dark_count, state.forced.size)
                },
            )
        },
        windowInsets = watchTopAppBarInsets(),
        navigationIcon = {
            BackButton(onClick = onBack)
        },
        actions = {
            if (!watch) {
                AppSortMenu(
                    onSortOrderChange = { sort.order = it },
                    keepInPlace = sort.keepInPlace,
                    onKeepInPlaceChange = { sort.keepInPlace = it },
                )
            }
            ExpressiveSwitch(
                checked = state.gateOn,
                onCheckedChange = state::applyGate,
                modifier = Modifier.padding(end = 16.dp),
            )
        },
    )
}

@Composable
private fun ForceDarkFilters(state: ForceDarkState, contentAlpha: Float) {
    FilterRow(modifier = Modifier.alpha(contentAlpha)) {
        AppFilterChip(
            modifier = Modifier.weight(1f),
            label = stringResource(R.string.force_dark_filter_not),
            count = state.apps.count { it.packageName !in state.forced },
            selected = !state.showOnlyForced,
            enabled = state.gateOn,
            onClick = { state.showOnlyForced = false },
        )
        AppFilterChip(
            modifier = Modifier.weight(1f),
            label = stringResource(R.string.force_dark_filter_forced),
            count = state.apps.count { it.packageName in state.forced },
            selected = state.showOnlyForced,
            enabled = state.gateOn,
            onClick = { state.showOnlyForced = true },
        )
        if (LocalWatch.current) {
            SearchToggleButton(
                open = state.searchOpen,
                onOpenChange = state::openSearch,
                contentDescription = stringResource(R.string.search_apps),
                enabled = state.gateOn,
            )
        }
    }
}

@Composable
private fun ForceDarkSearch(state: ForceDarkState, contentAlpha: Float) {
    ListSearch(
        query = state.query,
        onQueryChange = { state.query = it },
        hint = stringResource(R.string.search_apps),
        watchOpen = state.searchOpen,
        enabled = state.gateOn,
        modifier = Modifier.alpha(contentAlpha),
    )
}

@Composable
private fun ForceDarkRow(state: ForceDarkState, pi: PackageInfo) {
    val pm = LocalContext.current.packageManager
    SegmentedCard {
        ListItem(
            leadingContent = { AppIcon(pi) },
            headlineContent = { Text(appLabel(pm, pi)) },
            supportingContent = {
                AppRowLine(
                    text =
                        if (state.justToggled == pi.packageName) {
                            stringResource(R.string.force_dark_toggled)
                        } else {
                            pi.packageName
                        }
                ) {
                    AppStatusChips(pi, hidden = false)
                    ExpressiveSwitch(
                        checked = pi.packageName in state.forced,
                        enabled = state.running && state.gateOn,
                        onCheckedChange = { checked -> state.toggle(pi.packageName, checked) },
                    )
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

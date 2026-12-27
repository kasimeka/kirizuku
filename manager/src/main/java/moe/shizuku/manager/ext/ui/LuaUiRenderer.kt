package moe.shizuku.manager.ext.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.ui.applist.AppListContent
import moe.shizuku.manager.ext.ui.applist.AppListDisplayButton
import moe.shizuku.manager.ext.ui.applist.AppListView
import moe.shizuku.manager.ext.ui.applist.AppLists
import moe.shizuku.manager.ext.ui.applist.actOnPicked
import moe.shizuku.manager.ext.ui.applist.appListActions
import moe.shizuku.manager.ext.ui.applist.appListSearchToggle
import moe.shizuku.manager.ext.ui.applist.rememberAppListView
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.files.FileThumbnail
import moe.shizuku.manager.files.PictureSource
import moe.shizuku.manager.files.Thumbnails
import moe.shizuku.manager.ui.component.AppAlertDialog
import moe.shizuku.manager.ui.component.AppIcon
import moe.shizuku.manager.ui.component.AppRowLine
import moe.shizuku.manager.ui.component.BarNavigation
import moe.shizuku.manager.ui.component.BarRefresh
import moe.shizuku.manager.ui.component.BarSearchToggle
import moe.shizuku.manager.ui.component.BarSwitch
import moe.shizuku.manager.ui.component.BarTitle
import moe.shizuku.manager.ui.component.CancelDialog
import moe.shizuku.manager.ui.component.ChipEmphasis as AppChipEmphasis
import moe.shizuku.manager.ui.component.ChoiceRow
import moe.shizuku.manager.ui.component.ConfirmDialog
import moe.shizuku.manager.ui.component.DoneDialog
import moe.shizuku.manager.ui.component.EmptyMessage
import moe.shizuku.manager.ui.component.ErrorCard
import moe.shizuku.manager.ui.component.ExpressiveSwitch
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.ListSearch
import moe.shizuku.manager.ui.component.LoadingMessage
import moe.shizuku.manager.ui.component.MenuItem
import moe.shizuku.manager.ui.component.NameDialog
import moe.shizuku.manager.ui.component.Note
import moe.shizuku.manager.ui.component.PillButton
import moe.shizuku.manager.ui.component.PillButtonQuiet
import moe.shizuku.manager.ui.component.PinAppButton
import moe.shizuku.manager.ui.component.ProgressDialog
import moe.shizuku.manager.ui.component.RefreshBox
import moe.shizuku.manager.ui.component.RowLongPress
import moe.shizuku.manager.ui.component.ScreenTopBar
import moe.shizuku.manager.ui.component.ScrollingList
import moe.shizuku.manager.ui.component.SectionHeader
import moe.shizuku.manager.ui.component.SectionTitle
import moe.shizuku.manager.ui.component.SegmentedCard
import moe.shizuku.manager.ui.component.SegmentedChoice
import moe.shizuku.manager.ui.component.SegmentedColumn
import moe.shizuku.manager.ui.component.SegmentedListItem
import moe.shizuku.manager.ui.component.StatusChip
import moe.shizuku.manager.ui.component.TooltipPlacement
import moe.shizuku.manager.ui.component.UserChip
import moe.shizuku.manager.ui.component.WatchKeyboardFirstBackHandler
import moe.shizuku.manager.ui.component.WithTooltip
import moe.shizuku.manager.ui.component.appLabel
import moe.shizuku.manager.ui.component.blackThemeEndEdge
import moe.shizuku.manager.ui.component.blackThemeOutline
import moe.shizuku.manager.ui.component.televisionFocusShape
import moe.shizuku.manager.ui.component.televisionTextInput
import moe.shizuku.manager.ui.filter.FilterButton
import moe.shizuku.manager.ui.selection.SelectionTopBar
import moe.shizuku.manager.ui.theme.LocalAmoledTheme
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.users.UserId

private const val PROGRESS_HEIGHT_DP = 6

/** Sets back what is off yet can still be used, so its text has to stay readable. */
private const val DIMMED_ALPHA = 0.75f
private val SCREEN_PADDING_DP = 16.dp
private val TILE_ICON_SIZE = 40.dp

/** The room a floating button takes at a list's end, so that the last row scrolls clear of it. */
private val FAB_CLEARANCE = 88.dp

/** The same for the smaller button that scrolls a list to its top. */
private val SCROLL_TO_TOP_CLEARANCE = 72.dp

private val THUMBNAIL_SIZE = 40.dp

/** About a row with a supporting line, so that the list keeps its length while such rows load. */
private val PENDING_ROW_HEIGHT = 72.dp

private const val SELECTION_LABELS_MAX = 2
private const val SELECTION_ICONS_MAX = 3

private val LocalListEndPadding = compositionLocalOf { SCREEN_PADDING_DP }

/** Whether it brings a scroll of its own, inside which another cannot be. */
private val UiNode.scrollsItself: Boolean
    get() =
        when (this) {
            is UiNode.ListContainer,
            is UiNode.PagedList,
            is UiNode.AppList,
            is UiNode.CodeLog -> true
            is UiNode.Column -> children.any { it.scrollsItself }
            else -> false
        }

/** The scroll position of each list a screen has shown, kept while another or none is shown. */
private val LocalListStates =
    staticCompositionLocalOf<SaveableStateHolder> { error("no extension screen around this list") }

private val LocalOnWindow =
    staticCompositionLocalOf<(String, WindowRequest) -> Unit> { error("no extension screen around this list") }

private val LocalOnAppList =
    staticCompositionLocalOf<(AppListEvent) -> Unit> { error("no extension screen around this list") }

private val LocalAppLists = staticCompositionLocalOf<AppLists> { error("no extension screen around this list") }

/** The one that the top bar works for, so that both show the same. */
private val LocalAppListInFront = compositionLocalOf<AppListView?> { null }

/** How far a column stands in from the screen's edges, which a list in it takes back for margins of its own. */
private val LocalColumnMargin = compositionLocalOf { 0.dp }

private fun Modifier.wider(margin: Dp): Modifier = layout { measurable, constraints ->
    val extra = margin.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = extra * 2))
    layout(placeable.width - extra * 2, placeable.height) { placeable.place(-extra, 0) }
}

/** How wide the start of a row is. The rows of a paged list are alike, whether they have a picture or an icon. */
private val LocalRowStart = compositionLocalOf<Dp> { Dp.Unspecified }

/** What the `thumbnail` of a row or the `source` of a picture names; null for what this extension may not show. */
internal val LocalPictureSource = staticCompositionLocalOf<(String) -> PictureSource?> { { null } }

internal fun pictureSource(named: String, showsFiles: Boolean, isPicked: (String) -> Boolean): PictureSource? {
    val file = if (showsFiles) FileThumbnail.parse(named) else null
    return if (file != null) PictureSource.OfFile(file) else PictureSource.At(named).takeIf { isPicked(named) }
}

/**
 * [showsFiles] when the extension may read files, whose pictures it can then show, and [isPicked] for a uri that it was
 * given.
 */
@Composable
fun LuaExtensionScreen(
    title: String,
    extension: ExtensionId,
    state: UiScreenState,
    showsFiles: Boolean,
    isPicked: (String) -> Boolean,
    onBack: () -> Unit,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
    onWindow: (String, WindowRequest) -> Unit,
    onAppList: (AppListEvent) -> Unit,
) {
    if (state !is UiScreenState.Ready) WatchKeyboardFirstBackHandler(onBack)
    when (state) {
        UiScreenState.Loading ->
            Column(modifier = Modifier.fillMaxSize()) {
                ScreenTopBar(BarTitle.Text(title), navigation = BarNavigation.Back(onBack))
                LoadingMessage()
            }
        is UiScreenState.Failed ->
            Column(modifier = Modifier.fillMaxSize()) {
                ScreenTopBar(BarTitle.Text(title), navigation = BarNavigation.Back(onBack))
                Box(modifier = Modifier.fillMaxWidth().padding(SCREEN_PADDING_DP)) {
                    ErrorCard {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(state.message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        is UiScreenState.Ready ->
            CompositionLocalProvider(
                LocalOnWindow provides onWindow,
                LocalOnAppList provides onAppList,
                LocalAppLists provides remember(extension) { AppLists(extension) },
                LocalPictureSource provides { pictureSource(it, showsFiles, isPicked) },
                LocalListStates provides rememberSaveableStateHolder(),
            ) {
                RenderScreen(
                    screen = state.screen,
                    fallbackTitle = title,
                    onBack = onBack,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onChange = onChange,
                )
            }
    }
}

/** The top bar's search on a phone, which the host opens and closes by itself; the extension only gets the query. */
private class TopBarSearch(query: String) {
    var open by mutableStateOf(false)
    var query by mutableStateOf(query)
    var lastSent by mutableStateOf(query)

    fun type(next: String, send: (String) -> Unit) {
        query = next
        lastSent = next
        send(next)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenderScreen(
    screen: UiScreenNode,
    fallbackTitle: String,
    onBack: () -> Unit,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    var displaySheetOpen by remember { mutableStateOf(false) }
    // Held here and not in the top bar, which gives way to the selection's while rows are selected. A screen without a
    // top bar keeps the search of the last one that had it.
    val topBarSearchId = screen.topBar?.searchId
    var searchId by remember { mutableStateOf(topBarSearchId) }
    if (screen.topBar != null && searchId != topBarSearchId) searchId = topBarSearchId
    val search = remember(searchId) { TopBarSearch(screen.topBar?.searchQuery.orEmpty()) }
    val closeSearch: () -> Unit = {
        search.open = false
        searchId?.let { id -> search.type("") { onChange(id, LuaValue.Str(it)) } }
    }
    // The one handler of a screen, never added or removed by what it shows, so that no press gets past it. Beyond the
    // search, which only the host knows of, [UiScreenNode.backStep] decides.
    WatchKeyboardFirstBackHandler { if (search.open && screen.topBar != null) closeSearch() else onBack() }

    val appLists = LocalAppLists.current
    val appList = screen.appListInFront()?.let { rememberAppListView(it, appLists.of(it)) }

    val drawerOpener: (() -> Unit)? =
        screen.drawer
            ?.takeIf { it.sections.isNotEmpty() && !LocalWatch.current }
            ?.let { drawer -> { onChange(drawer.id, LuaValue.Bool(true)) } }

    val screenContent: @Composable () -> Unit = {
        WithBottomBar(screen.bottomBar, onClick, onLongClick, onChange) {
            Column(modifier = Modifier.fillMaxSize()) {
                val selBar = screen.selectionTopBar
                val topBar = screen.topBar
                if (selBar != null) {
                    ScreenTopBar(
                        title = BarTitle.Text(stringResource(R.string.batch_selected_count, selBar.count)),
                        navigation =
                            BarNavigation.Close(stringResource(R.string.manage_selection_close)) {
                                onClick(selBar.closeId)
                            },
                        actions = {
                            val allSelected = selBar.total > 0 && selBar.count >= selBar.total
                            IconAction(
                                Icons.Filled.SelectAll,
                                contentDescription =
                                    stringResource(
                                        if (allSelected) R.string.manage_clear_selection else R.string.manage_select_all
                                    ),
                                enabled = selBar.total > 0,
                            ) {
                                onClick(selBar.selectAllId)
                            }
                            RenderSelectionActions(selBar.actions, onClick)
                        },
                    )
                } else if (appList != null && appList.holder.selection.active) {
                    AppListSelectionBar(appList)
                } else if (topBar != null) {
                    RenderTopBar(
                        topBar = topBar,
                        appList = appList,
                        search = search,
                        onCloseSearch = closeSearch,
                        onBack = onBack,
                        onOpenDrawer = drawerOpener,
                        onClick = onClick,
                        onChange = onChange,
                        onOpenDisplay = { displaySheetOpen = true },
                    )
                } else {
                    ScreenTopBar(
                        BarTitle.Text(fallbackTitle),
                        navigation = BarNavigation.Back(onBack),
                        watchSearch = appList?.let { appListSearchToggle(it) },
                        filter = appList?.let { { FilterButton(it.filter) } },
                        display = appList?.let { { AppListDisplayButton(it) } },
                    )
                }

                val breadcrumbs = screen.breadcrumbs
                if (breadcrumbs != null && breadcrumbs.items.isNotEmpty()) {
                    RenderBreadcrumbs(breadcrumbs, onClick)
                }

                val filterBar = screen.filterBar
                if (filterBar != null && filterBar.pills.isNotEmpty() && !LocalWatch.current) {
                    RenderFilterPills(filterBar, onClick)
                }

                val contentModifier =
                    Modifier.fillMaxWidth()
                        .weight(1f)
                        .then(if (screen.dimmed) Modifier.alpha(DIMMED_ALPHA) else Modifier)
                val tabs = screen.tabs
                val body = screen.body
                if (tabs != null && tabs.items.isNotEmpty()) {
                    CompositionLocalProvider(LocalAppListInFront provides appList) {
                        RenderTabs(tabs, contentModifier, onClick, onLongClick, onChange)
                    }
                } else if (body != null) {
                    // A list brings margins of its own, inside what scrolls.
                    val margins =
                        if (body is UiNode.Column) {
                            Modifier.padding(start = SCREEN_PADDING_DP, end = SCREEN_PADDING_DP, bottom = 8.dp)
                        } else {
                            Modifier
                        }
                    Box(modifier = contentModifier.then(margins)) {
                        val endPadding = if (screen.fabMenu != null) FAB_CLEARANCE else SCREEN_PADDING_DP
                        CompositionLocalProvider(
                            LocalListEndPadding provides endPadding,
                            LocalAppListInFront provides appList,
                            LocalColumnMargin provides if (body is UiNode.Column) SCREEN_PADDING_DP else 0.dp,
                        ) {
                            RenderNode(body, onClick, onLongClick, onChange)
                        }
                    }
                }
            }

            screen.fabMenu?.let { fabMenu ->
                RenderFabMenu(
                    fabMenu = fabMenu,
                    modifier = Modifier.align(Alignment.BottomEnd),
                    onClick = onClick,
                    onChange = onChange,
                )
            }
        }
    }

    val drawer = screen.drawer
    if (drawer != null && drawer.sections.isNotEmpty() && !LocalWatch.current) {
        val drawerState = rememberDrawerState(if (drawer.open) DrawerValue.Open else DrawerValue.Closed)
        LaunchedEffect(drawer.open) {
            if (drawer.open && !drawerState.isOpen) {
                drawerState.open()
            } else if (!drawer.open && drawerState.isOpen) {
                drawerState.close()
            }
        }
        LaunchedEffect(drawerState.currentValue) {
            val isOpen = drawerState.currentValue == DrawerValue.Open
            if (isOpen != drawer.open) {
                onChange(drawer.id, LuaValue.Bool(isOpen))
            }
        }
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(modifier = Modifier.blackThemeEndEdge()) {
                    drawer.title?.let { title ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp).semantics { heading() },
                        )
                    }
                    Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                        drawer.sections.forEachIndexed { sectionIndex, section ->
                            if (sectionIndex > 0) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                            }
                            section.title?.let { sectionTitle ->
                                Text(
                                    text = sectionTitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
                                )
                            }
                            section.items.forEach { item ->
                                NavigationDrawerItem(
                                    label = { Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    selected = item.selected,
                                    onClick = { onClick(item.id) },
                                    icon =
                                        item.icon?.let { iconName ->
                                            { Icon(IconRegistry.resolve(iconName), contentDescription = null) }
                                        },
                                    badge = drawerItemEnd(item, onClick),
                                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                                )
                            }
                        }
                    }
                }
            },
            content = screenContent,
        )
    } else {
        screenContent()
    }

    screen.viewer?.let { ImageViewer(it, onClick, onChange) }

    screen.dialog?.let { dialog ->
        RenderDialog(dialog, onClick, onLongClick, onChange)
    }

    screen.sheet?.let { sheet ->
        ModalBottomSheet(onDismissRequest = { onClick("${sheet.id}:dismiss") }) {
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .then(
                            if (sheet.content.scrollsItself) Modifier
                            else Modifier.verticalScroll(rememberScrollState())
                        )
                        .padding(SCREEN_PADDING_DP),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    sheet.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                RenderNode(sheet.content, onClick, onLongClick, onChange)
            }
        }
    }

    val displayMenu = screen.topBar?.displayMenu
    if (displaySheetOpen && displayMenu != null) {
        ModalBottomSheet(onDismissRequest = { displaySheetOpen = false }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(SCREEN_PADDING_DP),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.tab_display),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                displayMenu.orders.forEach { option ->
                    ChoiceRow(
                        selected = option.value == displayMenu.selectedOrder,
                        label = option.label,
                        onClick = {
                            onChange(displayMenu.id, LuaValue.Str(option.value))
                            displaySheetOpen = false
                        },
                    )
                }
                displayMenu.switches.forEach { sw ->
                    SegmentedListItem(
                        headlineContent = { Text(sw.label) },
                        switchState = sw.checked,
                        onSwitchChange = { onChange(sw.id, LuaValue.Bool(it)) },
                    )
                }
                displayMenu.actions.forEach { action ->
                    PillButtonQuiet(
                        onClick = {
                            displaySheetOpen = false
                            onClick(action.id)
                        },
                        enabled = action.enabled,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(action.label)
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderBreadcrumbs(
    breadcrumbs: UiBreadcrumbs,
    onClick: (String) -> Unit,
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(breadcrumbs.items.size, breadcrumbs.items.lastOrNull()?.id) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState).padding(horizontal = SCREEN_PADDING_DP),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        breadcrumbs.items.forEachIndexed { index, item ->
            val isLast = index == breadcrumbs.items.lastIndex
            if (index > 0) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            Surface(
                selected = isLast,
                onClick = { onClick(item.id) },
                shape = CircleShape,
                color = if (isLast) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                modifier = Modifier.semantics { role = Role.Button },
            ) {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.labelLarge,
                    color =
                        if (isLast) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** [content] with [bar] below it, out of what scrolls. */
@Composable
private fun WithBottomBar(
    bar: UiBottomBar?,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().weight(1f), content = content)
        if (bar != null) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Column {
                    if (LocalAmoledTheme.current) HorizontalDivider()
                    Column(
                        modifier = Modifier.padding(horizontal = SCREEN_PADDING_DP, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        bar.child?.let { RenderNode(it, onClick, onLongClick, onChange) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            bar.buttons.forEach { RenderButton(it, onClick, Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderButton(node: UiNode.Button, onClick: (String) -> Unit, modifier: Modifier = Modifier) {
    if (node.quiet) {
        PillButtonQuiet(onClick = { onClick(node.id) }, modifier = modifier, enabled = node.enabled) {
            Text(node.label)
        }
    } else {
        PillButton(onClick = { onClick(node.id) }, modifier = modifier, enabled = node.enabled) { Text(node.label) }
    }
}

/** The FAB turns into the menu's close button; its icon changes when that is half done. */
private const val HALFWAY = 0.5f

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RenderFabMenu(
    fabMenu: UiFabMenu,
    modifier: Modifier,
    onClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    val stateText = stringResource(if (fabMenu.expanded) R.string.menu_expanded else R.string.menu_collapsed)
    FloatingActionButtonMenu(
        expanded = fabMenu.expanded,
        modifier = modifier,
        button = {
            WithTooltip(label = fabMenu.label) {
                ToggleFloatingActionButton(
                    checked = fabMenu.expanded,
                    onCheckedChange = { onChange(fabMenu.id, LuaValue.Bool(it)) },
                    modifier =
                        Modifier.semantics {
                            stateDescription = stateText
                            contentDescription = fabMenu.label
                        },
                ) {
                    val icon by remember {
                        derivedStateOf {
                            if (checkedProgress > HALFWAY) Icons.Filled.Close else IconRegistry.resolve(fabMenu.icon)
                        }
                    }
                    Icon(
                        painter = rememberVectorPainter(icon),
                        contentDescription = null,
                        modifier = Modifier.animateIcon({ checkedProgress }),
                    )
                }
            }
        },
    ) {
        // Material's menu has no way to show an item that cannot be used.
        fabMenu.items
            .filter { it.enabled }
            .forEach { item ->
                FloatingActionButtonMenuItem(
                    onClick = {
                        onChange(fabMenu.id, LuaValue.Bool(false))
                        onClick(item.id)
                    },
                    icon = { Icon(IconRegistry.resolve(item.icon ?: "outlined.add"), contentDescription = null) },
                    text = { Text(item.label) },
                )
            }
    }
}

private fun drawerItemEnd(item: UiDrawerItem, onClick: (String) -> Unit): (@Composable () -> Unit)? {
    val badge = item.badge
    val action = item.action
    if (badge == null && action == null) return null
    return {
        Row(verticalAlignment = Alignment.CenterVertically) {
            badge?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            action?.let {
                IconAction(IconRegistry.resolve(it.icon), it.label, enabled = it.enabled) { onClick(it.id) }
            }
        }
    }
}

@Composable
private fun AppListSelectionBar(appList: AppListView) {
    val pm = LocalContext.current.packageManager
    val onEvent = LocalOnAppList.current
    val selection = appList.holder.selection
    // The number alone: an extension's actions, which each say how many they change, need the room.
    SelectionTopBar(selection, appList.shown.map { it.app }, title = selection.value.keys.size.toString()) {
        RenderSelectionActions(appListActions(appList)) { action ->
            appList.actOnPicked(action) { appLabel(pm, it.info) }?.let(onEvent)
        }
    }
}

@Composable
private fun RenderTopBar(
    topBar: UiTopBar,
    appList: AppListView?,
    search: TopBarSearch,
    onCloseSearch: () -> Unit,
    onBack: () -> Unit,
    onOpenDrawer: (() -> Unit)?,
    onClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
    onOpenDisplay: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val searchId = topBar.searchId
    val filterButton = topBar.filterButton
    val displayMenu = topBar.displayMenu
    val isWatch = LocalWatch.current
    val externalSearchQuery = topBar.searchQuery.orEmpty()
    LaunchedEffect(externalSearchQuery) {
        if (externalSearchQuery != search.lastSent && !search.open && !topBar.searchMode) {
            search.query = externalSearchQuery
            search.lastSent = externalSearchQuery
        }
    }

    if ((topBar.searchMode || search.open) && searchId != null) {
        val closeId = topBar.searchCloseId ?: "${searchId}_close"
        ScreenTopBar(
            title =
                BarTitle.Search(
                    query = search.query,
                    onQueryChange = { next -> search.type(next) { onChange(searchId, LuaValue.Str(it)) } },
                    hint = topBar.searchHint ?: stringResource(R.string.search_apps),
                ),
            navigation =
                BarNavigation.Close(stringResource(R.string.shell_search_close)) {
                    if (search.open) onCloseSearch() else onClick(closeId)
                },
            actions = {
                topBar.searchMatchText?.let { matchText ->
                    Text(
                        text = matchText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                topBar.searchPrevId?.let { prevId ->
                    IconAction(
                        Icons.Filled.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.shell_search_previous),
                    ) {
                        onClick(prevId)
                    }
                }
                topBar.searchNextId?.let { nextId ->
                    IconAction(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.shell_search_next),
                    ) {
                        onClick(nextId)
                    }
                }
            },
        )
        return
    }

    ScreenTopBar(
        title = BarTitle.Text(topBar.title, topBar.subtitle),
        navigation =
            when (topBar.navigation) {
                UiNavigation.NONE -> null
                UiNavigation.BACK -> BarNavigation.Back(onBack)
                UiNavigation.DRAWER -> onOpenDrawer?.let(BarNavigation::Drawer) ?: BarNavigation.Back(onBack)
            },
        refresh =
            if (topBar.refresh) {
                BarRefresh(refreshing = topBar.refreshing) { onClick("refresh") }
            } else {
                null
            },
        watchSearch =
            if (searchId != null) {
                BarSearchToggle(
                    open = topBar.searchOpen,
                    onOpenChange = { onChange("${searchId}_open", LuaValue.Bool(it)) },
                    contentDescription = topBar.searchHint ?: stringResource(R.string.search_apps),
                )
            } else {
                appList?.let { appListSearchToggle(it) }
            },
        switch =
            topBar.switchChecked?.let { checked ->
                topBar.switchId?.let { switchId ->
                    BarSwitch(
                        checked = checked,
                        onCheckedChange = { onChange(switchId, LuaValue.Bool(it)) },
                        enabled = topBar.switchEnabled,
                    )
                }
            },
        filter =
            if (filterButton != null) {
                {
                    WithTooltip(stringResource(R.string.filter), placement = TooltipPlacement.Below) {
                        IconButton(onClick = { onClick(filterButton.id) }) {
                            BadgedBox(
                                badge = {
                                    if (filterButton.activeCount > 0) {
                                        Badge { Text(filterButton.activeCount.toString()) }
                                    }
                                }
                            ) {
                                Icon(Icons.Filled.FilterList, contentDescription = stringResource(R.string.filter))
                            }
                        }
                    }
                }
            } else {
                appList?.let { { FilterButton(it.filter) } }
            },
        display =
            if (displayMenu != null) {
                {
                    IconAction(
                        Icons.Outlined.Tune,
                        contentDescription = stringResource(R.string.tab_display),
                        onClick = onOpenDisplay,
                    )
                }
            } else {
                appList?.let { { AppListDisplayButton(it) } }
            },
        overflow =
            if (topBar.menu.isNotEmpty()) {
                {
                    IconMenu(
                        Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.more_options),
                        expanded = menuOpen,
                        onExpandedChange = { menuOpen = it },
                    ) {
                        topBar.menu.forEach { item ->
                            MenuItem(
                                label = item.label,
                                icon = item.icon?.let(IconRegistry::resolve),
                                enabled = item.enabled,
                                onClick = {
                                    menuOpen = false
                                    onClick(item.id)
                                },
                            )
                        }
                    }
                }
            } else {
                null
            },
        actions = {
            if (!isWatch && searchId != null) {
                IconAction(
                    icon = Icons.Outlined.Search,
                    contentDescription = topBar.searchHint ?: stringResource(R.string.search_apps),
                    onClick = {
                        search.query = externalSearchQuery
                        search.lastSent = externalSearchQuery
                        search.open = true
                    },
                )
            }
            topBar.actions.forEach { action ->
                IconAction(
                    icon = IconRegistry.resolve(action.icon),
                    contentDescription = action.label,
                    enabled = action.enabled,
                ) {
                    onClick(action.id)
                }
            }
        },
    )
}

@Composable
private fun RenderSelectionActions(actions: List<UiAction>, onClick: (String) -> Unit) {
    // Labels fit for a couple of actions. More of them are icons, and what is left over goes into the menu.
    val asIcons = actions.size > SELECTION_LABELS_MAX && !LocalWatch.current
    val icons = if (asIcons) actions.takeWhile { it.icon != null }.take(SELECTION_ICONS_MAX) else emptyList()
    icons.forEach { action ->
        IconAction(
            IconRegistry.resolve(action.icon),
            contentDescription = action.label,
            enabled = action.enabled,
        ) {
            onClick(action.id)
        }
    }
    if (LocalWatch.current || asIcons) {
        var open by remember { mutableStateOf(false) }
        IconMenu(
            Icons.Filled.MoreVert,
            contentDescription = stringResource(R.string.more_options),
            expanded = open,
            onExpandedChange = { open = it },
        ) {
            actions.drop(icons.size).forEach { action ->
                MenuItem(
                    label = action.label,
                    icon = action.icon?.let(IconRegistry::resolve),
                    enabled = action.enabled,
                    onClick = {
                        open = false
                        onClick(action.id)
                    },
                )
            }
        }
    } else {
        actions.forEach { action ->
            PillButtonQuiet(
                onClick = { onClick(action.id) },
                enabled = action.enabled,
                modifier = Modifier.padding(end = 4.dp),
            ) {
                Text(action.label)
            }
        }
    }
}

@Composable
private fun RenderFilterPills(filterBar: UiFilterBar, onClick: (String) -> Unit) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = SCREEN_PADDING_DP, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        filterBar.pills.forEach { pill ->
            val label = if (pill.operatorLabel != null) "${pill.operatorLabel} ${pill.label}" else pill.label
            InputChip(
                selected = true,
                onClick = { onClick(pill.id) },
                label = { Text(label) },
                trailingIcon = { Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp)) },
            )
        }
        filterBar.clearId?.let { clearId ->
            AssistChip(onClick = { onClick(clearId) }, label = { Text(stringResource(R.string.clear)) })
        }
    }
}

@Composable
private fun RenderTabs(
    tabs: UiTabs,
    modifier: Modifier,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = tabs.selectedIndex) { tabs.items.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(tabs.selectedIndex) {
        if (pagerState.currentPage != tabs.selectedIndex) {
            pagerState.animateScrollToPage(tabs.selectedIndex)
        }
    }
    LaunchedEffect(pagerState.settledPage) {
        if (pagerState.settledPage != tabs.selectedIndex) {
            onChange(tabs.id, LuaValue.of(pagerState.settledPage))
        }
    }
    Column(modifier = modifier) {
        PrimaryTabRow(selectedTabIndex = pagerState.currentPage) {
            tabs.items.forEachIndexed { index, tab ->
                Tab(
                    selected = pagerState.currentPage == index,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(index) }
                        onChange(tabs.id, LuaValue.of(index))
                    },
                    text = { Text(tab.label) },
                )
            }
        }
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = tabs.swipeEnabled,
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) { page ->
            RenderNode(tabs.items[page].content, onClick, onLongClick, onChange)
        }
    }
}

@Composable
private fun RenderAppList(node: UiNode.AppList) {
    val inFront = LocalAppListInFront.current?.takeIf { it.node == node }
    val view = inFront ?: rememberAppListView(node, LocalAppLists.current.of(node))
    AppListContent(view, LocalListEndPadding.current, LocalOnAppList.current)
}

/**
 * Rows edge to edge with nothing between them, as many as the extension says there are. Only a window of them is
 * loaded: the rest hold their place, and the window follows what is on screen.
 */
@Composable
private fun RenderPagedList(
    list: UiNode.PagedList,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    val onWindow = LocalOnWindow.current
    LocalListStates.current.SaveableStateProvider(list.id) {
        val listState = rememberLazyListState()
        val window = list.window
        LaunchedEffect(window) {
            snapshotFlow {
                    val seen = listState.layoutInfo.visibleItemsInfo
                    if (seen.isEmpty()) null else window.requestFor(seen.first().index, seen.last().index)
                }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { onWindow(list.id, it) }
        }
        ScrollingList(
            bottomPadding = LocalListEndPadding.current,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = LocalListEndPadding.current),
            spacing = 0.dp,
            listState = listState,
        ) {
            items(window.total) { index ->
                val row = window.rowAt(index)
                if (row == null) {
                    Spacer(modifier = Modifier.fillMaxWidth().height(PENDING_ROW_HEIGHT))
                } else {
                    CompositionLocalProvider(LocalRowStart provides THUMBNAIL_SIZE) {
                        RenderNode(list.items[row], onClick, onLongClick, onChange)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RenderNode(
    node: UiNode,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    when (node) {
        is UiNode.AppList -> RenderAppList(node)
        is UiNode.ListContainer -> {
            val content: @Composable () -> Unit = {
                ScrollingList(
                    bottomPadding = SCREEN_PADDING_DP,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding =
                        PaddingValues(
                            start = SCREEN_PADDING_DP,
                            top = SCREEN_PADDING_DP,
                            end = SCREEN_PADDING_DP,
                            bottom = SCROLL_TO_TOP_CLEARANCE,
                        ),
                    spacing = node.spacingDp.dp,
                ) {
                    items(node.items.size) { index ->
                        RenderNode(node.items[index], onClick, onLongClick, onChange)
                    }
                }
            }
            val onRefreshId = node.onRefreshId
            if (onRefreshId != null) {
                RefreshBox(isRefreshing = node.refreshing, onRefresh = { onClick(onRefreshId) }) {
                    content()
                }
            } else {
                content()
            }
        }
        is UiNode.PagedList -> RenderPagedList(node, onClick, onLongClick, onChange)
        is UiNode.Column ->
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(node.spacingDp.dp)) {
                node.children.forEach { child ->
                    val shouldFill = child is UiNode.CodeLog || (child is UiNode.ListContainer && child.fillHeight)
                    if (child is UiNode.AppList) {
                        Box(modifier = Modifier.wider(LocalColumnMargin.current).fillMaxWidth().weight(1f)) {
                            RenderAppList(child)
                        }
                    } else if (shouldFill) {
                        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                            RenderNode(child, onClick, onLongClick, onChange)
                        }
                    } else {
                        RenderNode(child, onClick, onLongClick, onChange)
                    }
                }
            }
        is UiNode.Row -> {
            val rowMod =
                Modifier.fillMaxWidth()
                    .then(if (node.imePadding) Modifier.imePadding() else Modifier)
                    .then(if (node.scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
            Row(
                modifier = rowMod,
                horizontalArrangement = Arrangement.spacedBy(node.spacingDp.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                node.children.forEach { child ->
                    if (!node.scrollable && child is UiNode.TextField) {
                        Box(modifier = Modifier.weight(1f)) {
                            RenderNode(child, onClick, onLongClick, onChange)
                        }
                    } else {
                        RenderNode(child, onClick, onLongClick, onChange)
                    }
                }
            }
        }
        is UiNode.FlowRow ->
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(node.spacingDp.dp),
                verticalArrangement = Arrangement.spacedBy(node.spacingDp.dp),
            ) {
                node.children.forEach { RenderNode(it, onClick, onLongClick, onChange) }
            }
        is UiNode.SegmentedCard -> {
            val interaction =
                if (node.onClickId != null || node.onLongClickId != null) {
                    Modifier.combinedClickable(
                            role = Role.Button,
                            onLongClickLabel = node.onLongClickId?.let { stringResource(R.string.row_select) },
                            onClick = { node.onClickId?.let(onClick) },
                            onLongClick = node.onLongClickId?.let { id -> { onLongClick(id) } },
                        )
                        .semantics { if (node.selected) selected = true }
                } else {
                    Modifier
                }
            val color =
                if (node.selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    when (node.tone) {
                        CardTone.DEFAULT,
                        CardTone.HIGH -> MaterialTheme.colorScheme.surfaceContainerHigh
                        CardTone.ERROR -> MaterialTheme.colorScheme.errorContainer
                    }
                }
            val needsPadding =
                node.child !is UiNode.ListItem &&
                    node.child !is UiNode.SwitchRow &&
                    node.child !is UiNode.ChoiceRow &&
                    node.child !is UiNode.AppRow &&
                    node.child !is UiNode.SegmentedColumn
            SegmentedCard(
                modifier = if (node.dimmed) Modifier.alpha(DIMMED_ALPHA) else Modifier,
                color = color,
                interaction = interaction,
            ) {
                if (needsPadding) {
                    Box(modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                        RenderNode(node.child, onClick, onLongClick, onChange)
                    }
                } else {
                    RenderNode(node.child, onClick, onLongClick, onChange)
                }
            }
        }
        is UiNode.SegmentedColumn ->
            SegmentedColumn {
                node.items.forEach { child ->
                    val needsPadding =
                        child is UiNode.Column ||
                            child is UiNode.Row ||
                            child is UiNode.FlowRow ||
                            child is UiNode.TextBlock ||
                            child is UiNode.Note ||
                            child is UiNode.Progress
                    item {
                        if (needsPadding) {
                            Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                                RenderNode(child, onClick, onLongClick, onChange)
                            }
                        } else {
                            RenderNode(child, onClick, onLongClick, onChange)
                        }
                    }
                }
            }
        is UiNode.ListItem -> RenderListItem(node, onClick, onLongClick, onChange)
        is UiNode.AppRow -> RenderAppRow(node, onClick, onLongClick, onChange)
        is UiNode.SectionHeader -> SectionHeader(node.text)
        is UiNode.SectionTitle -> SectionTitle(node.text)
        is UiNode.Note -> Note(node.text, error = node.error)
        is UiNode.TextBlock -> {
            val textMod =
                if (node.scrollable) {
                    Modifier.fillMaxWidth()
                        .heightIn(max = TEXT_BLOCK_HEIGHT_MAX_DP.dp)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                } else {
                    Modifier
                }
            val textStyle =
                when (node.style) {
                    UiTextStyle.DISPLAY_SMALL -> MaterialTheme.typography.displaySmall
                    UiTextStyle.HEADLINE_MEDIUM -> MaterialTheme.typography.headlineMedium
                    UiTextStyle.TITLE_MEDIUM -> MaterialTheme.typography.titleMedium
                    UiTextStyle.TITLE_SMALL -> MaterialTheme.typography.titleSmall
                    UiTextStyle.BODY_MEDIUM -> MaterialTheme.typography.bodyMedium
                    UiTextStyle.BODY_SMALL -> MaterialTheme.typography.bodySmall
                    UiTextStyle.LABEL_MEDIUM -> MaterialTheme.typography.labelMedium
                    UiTextStyle.LABEL_SMALL -> MaterialTheme.typography.labelSmall
                }
            Text(
                node.text,
                modifier = textMod,
                fontFamily = if (node.monospace) FontFamily.Monospace else FontFamily.Default,
                style = textStyle,
                color = if (node.muted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                maxLines = node.maxLines ?: Int.MAX_VALUE,
                overflow = if (node.maxLines != null) TextOverflow.Ellipsis else TextOverflow.Clip,
            )
        }
        is UiNode.IconAction ->
            IconAction(
                icon = IconRegistry.resolve(node.icon),
                contentDescription = node.label,
                enabled = node.enabled,
            ) {
                onClick(node.id)
            }
        is UiNode.Button -> RenderButton(node, onClick)
        is UiNode.SwitchRow ->
            SegmentedListItem(
                headlineContent = { Text(node.label) },
                supportingContent = node.supporting?.let { s -> { Text(s) } },
                enabled = node.enabled,
                switchState = node.checked,
                switchEnabled = node.enabled,
                onSwitchChange = { onChange(node.id, LuaValue.Bool(it)) },
            )
        is UiNode.ChoiceRow ->
            ChoiceRow(
                selected = node.selected,
                label = node.label,
                supporting = node.supporting,
                enabled = node.enabled,
                onClick = { onClick(node.id) },
            )
        is UiNode.SegmentedChoice ->
            SegmentedChoice(
                options = node.options.map { it.value },
                selected = node.selected,
                onSelect = { onChange(node.id, LuaValue.Str(it)) },
                label = { value -> node.options.firstOrNull { it.value == value }?.label ?: value },
            )
        is UiNode.Dropdown -> RenderDropdown(node, onChange)
        is UiNode.FilterChip ->
            FilterChip(
                selected = node.selected,
                onClick = { onClick(node.id) },
                enabled = node.enabled,
                label = { Text(node.label, maxLines = 1, softWrap = false) },
            )
        is UiNode.AssistChip ->
            AssistChip(
                onClick = { onClick(node.id) },
                enabled = node.enabled,
                label = { Text(node.label, maxLines = 1, softWrap = false) },
            )
        is UiNode.TextField -> {
            var localValue by remember(node.id) { mutableStateOf(node.value) }
            var lastSent by remember(node.id) { mutableStateOf(node.value) }
            LaunchedEffect(node.value) {
                if (node.value != lastSent) {
                    localValue = node.value
                    lastSent = node.value
                }
            }
            OutlinedTextField(
                value = localValue,
                onValueChange = { next ->
                    localValue = next
                    lastSent = next
                    onChange(node.id, LuaValue.Str(next))
                },
                modifier = Modifier.fillMaxWidth().televisionTextInput(),
                shape = if (node.pill) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.small,
                label = node.label?.let { l -> { Text(l) } },
                placeholder = node.placeholder?.let { p -> { Text(p) } },
                supportingText = node.error?.let { e -> { Text(e) } },
                isError = node.error != null,
                singleLine = node.singleLine,
                enabled = node.enabled,
                textStyle =
                    if (node.monospace) {
                        MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                keyboardOptions =
                    when {
                        node.submitId != null -> KeyboardOptions(imeAction = ImeAction.Send)
                        node.numeric -> KeyboardOptions(keyboardType = KeyboardType.Number)
                        else -> KeyboardOptions.Default
                    },
                keyboardActions =
                    node.submitId?.let { submitId ->
                        KeyboardActions(onSend = { onClick(submitId) })
                    } ?: KeyboardActions.Default,
            )
        }
        is UiNode.SearchField -> {
            var localQuery by remember(node.id) { mutableStateOf(node.query) }
            var lastSent by remember(node.id) { mutableStateOf(node.query) }
            LaunchedEffect(node.query) {
                if (node.query != lastSent) {
                    localQuery = node.query
                    lastSent = node.query
                }
            }
            ListSearch(
                query = localQuery,
                onQueryChange = { next ->
                    localQuery = next
                    lastSent = next
                    onChange(node.id, LuaValue.Str(next))
                },
                hint = node.hint,
                watchOpen = node.watchOpen,
            )
        }
        is UiNode.Slider ->
            Column(modifier = Modifier.fillMaxWidth()) {
                node.label?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                val sliderState =
                    remember(node.id, node.min, node.max) {
                        SliderState(value = node.value.coerceIn(node.min, node.max), trackRange = node.min..node.max)
                    }
                LaunchedEffect(node.value) {
                    val target = node.value.coerceIn(node.min, node.max)
                    if (sliderState.value != target) sliderState.value = target
                }
                Slider(
                    state = sliderState,
                    modifier = Modifier.semantics { node.label?.let { contentDescription = it } },
                    onValueChange = {
                        sliderState.value = it
                        onChange(node.id, LuaValue.DoubleVal(it.toDouble()))
                    },
                )
            }
        is UiNode.Progress ->
            Column(
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val fraction = node.fraction
                if (fraction == null) {
                    ContainedLoadingIndicator()
                } else {
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height((node.heightDp ?: PROGRESS_HEIGHT_DP).dp),
                        color = resolveToneColor(node.tone),
                        strokeCap = StrokeCap.Round,
                    )
                }
                node.caption?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        is UiNode.Sparkline -> RenderSparkline(node)
        is UiNode.Grid -> RenderGrid(node, onClick, onLongClick, onChange)
        is UiNode.ColorSurface -> RenderColorSurface(node, onClick, onLongClick, onChange)
        is UiNode.SwatchStrip -> RenderSwatchStrip(node)
        is UiNode.Badge -> RenderBadge(node)
        is UiNode.CodeLog -> RenderCodeLog(node, onClick)
        is UiNode.Empty -> EmptyMessage(node.text)
        is UiNode.Loading -> LoadingMessage()
        is UiNode.ErrorCard ->
            ErrorCard(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(node.message, style = MaterialTheme.typography.bodyMedium)
                val actionId = node.actionId
                val actionLabel = node.actionLabel
                if (actionId != null && actionLabel != null) {
                    PillButton(onClick = { onClick(actionId) }) { Text(actionLabel) }
                }
            }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RenderListItem(
    item: UiNode.ListItem,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    val drawableRes = IconRegistry.resolveDrawable(item.iconDrawable)
    val icon: (@Composable () -> Unit)? =
        when {
            drawableRes != null -> {
                {
                    Icon(
                        painter = painterResource(drawableRes),
                        contentDescription = null,
                        modifier = Modifier.size(TILE_ICON_SIZE),
                    )
                }
            }
            item.icon != null -> {
                { Icon(IconRegistry.resolve(item.icon), contentDescription = null) }
            }
            else -> null
        }
    val thumbnail = item.thumbnail?.let { LocalPictureSource.current(it) }
    val leading: (@Composable () -> Unit)? =
        if (thumbnail == null) icon?.let { { RowStart(it) } }
        else {
            { FilePicture(thumbnail, icon) }
        }
    val checkboxChecked = item.checkboxChecked
    val actionId = item.actionId
    val actionIcon = item.actionIcon
    val action2Id = item.action2Id
    val action2Icon = item.action2Icon
    val onLongClickId = item.onLongClickId
    val switchId = item.switchId
    val trailing: (@Composable () -> Unit)? =
        when {
            checkboxChecked != null -> {
                { Checkbox(checked = checkboxChecked, onCheckedChange = null) }
            }
            item.chip != null ||
                actionId != null ||
                action2Id != null ||
                item.trailingChevron ||
                item.trailingText != null -> {
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        item.chip?.let { StatusChip(it.text, emphasis = mapEmphasis(it.emphasis)) }
                        item.trailingText?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (actionId != null && actionIcon != null) {
                            IconAction(
                                icon = IconRegistry.resolve(actionIcon),
                                contentDescription = item.actionLabel ?: actionId,
                                onClick = { onClick(actionId) },
                            )
                        }
                        if (action2Id != null && action2Icon != null) {
                            IconAction(
                                icon = IconRegistry.resolve(action2Icon),
                                contentDescription = item.action2Label ?: action2Id,
                                onClick = { onClick(action2Id) },
                            )
                        }
                        if (item.trailingChevron) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                        }
                    }
                }
            }
            else -> null
        }
    val maxLines = item.maxLines ?: Int.MAX_VALUE
    val overflow = if (item.maxLines != null) TextOverflow.Ellipsis else TextOverflow.Clip
    val baseMod =
        Modifier.then(if (item.dimmed) Modifier.alpha(DIMMED_ALPHA) else Modifier)
            .then(if (item.selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
    SegmentedListItem(
        modifier = baseMod,
        centerSlots = true,
        headlineContent = { Text(item.headline, maxLines = maxLines, overflow = overflow) },
        supportingContent = item.supporting?.let { s -> { Text(s, maxLines = maxLines, overflow = overflow) } },
        leadingContent = leading,
        trailingContent = trailing,
        enabled = item.enabled,
        onClick = item.id?.let { id -> { onClick(id) } },
        longPress = onLongClickId?.let { id -> RowLongPress(stringResource(R.string.row_select)) { onLongClick(id) } },
        selected = checkboxChecked ?: true.takeIf { item.selected },
        switchState = item.switchChecked,
        switchEnabled = item.switchEnabled,
        onSwitchChange =
            switchId?.let { id ->
                { checked -> onChange(id, LuaValue.Bool(checked)) }
            },
    )
}

@Composable
private fun RowStart(content: @Composable () -> Unit) {
    Box(modifier = Modifier.width(LocalRowStart.current), contentAlignment = Alignment.Center) { content() }
}

/** The small picture of a file. [content], its icon, stays until there is one, and where there is none. */
@Composable
private fun FilePicture(thumbnail: PictureSource, content: (@Composable () -> Unit)?) {
    val resolver = LocalContext.current.contentResolver
    val result by
        produceState(initialValue = Thumbnails.known(thumbnail), thumbnail) {
            value = Thumbnails.known(thumbnail)
            value = Thumbnails.load(resolver, thumbnail)
        }
    when (val shown = result) {
        is Thumbnails.Result.Picture ->
            Image(
                bitmap = shown.bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(THUMBNAIL_SIZE).clip(MaterialTheme.shapes.small),
            )
        Thumbnails.Result.None,
        null -> content?.let { RowStart(it) }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun RenderAppRow(
    row: UiNode.AppRow,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    val isWatch = LocalWatch.current
    val cardColor =
        if (row.selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    SegmentedCard(
        color = cardColor,
        interaction =
            Modifier.televisionFocusShape(MaterialTheme.shapes.large)
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = row.onLongClickId?.let { stringResource(R.string.row_select) },
                    onClick = { onClick(row.id) },
                    onLongClick = row.onLongClickId?.let { id -> { onLongClick(id) } },
                )
                .semantics { if (row.selecting) selected = row.selected },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SegmentedListItem(
                focusableOnTelevision = false,
                centerSlots = true,
                leadingContent = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val pinId = row.pinId
                        val pinnable = row.showPin && !isWatch && !row.selecting
                        if (pinnable && pinId != null) {
                            PinAppButton(pinned = row.pinned, onClick = { onClick(pinId) })
                        }
                        AppIcon(row.packageName)
                    }
                },
                headlineContent = {
                    Text(row.label ?: row.packageName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AppRowLine(row.subtitle ?: row.packageName) {
                            val hasChips = row.userId != 0 || row.pinned || row.chips.isNotEmpty()
                            if (hasChips && !isWatch) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (row.userId != 0) {
                                        UserChip(UserId(row.userId))
                                    }
                                    if (row.pinned) {
                                        StatusChip(
                                            stringResource(R.string.pinned),
                                            emphasis = moe.shizuku.manager.ui.component.ChipEmphasis.SOFT,
                                        )
                                    }
                                    row.chips.forEach { chip ->
                                        StatusChip(chip.text, emphasis = mapEmphasis(chip.emphasis))
                                    }
                                }
                            }
                        }
                        row.alsoInText?.let { also ->
                            Text(
                                also,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                trailingContent = {
                    when {
                        row.selecting -> Checkbox(checked = row.selected, onCheckedChange = null)
                        row.actionId != null ||
                            row.switchChecked != null ||
                            row.trailingText != null ||
                            row.trailingIcon != null ||
                            row.trailingChevron ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val rowActionId = row.actionId
                                val rowActionIcon = row.actionIcon
                                if (rowActionId != null && rowActionIcon != null) {
                                    IconAction(
                                        icon = IconRegistry.resolve(rowActionIcon),
                                        contentDescription = row.actionLabel ?: rowActionId,
                                        onClick = { onClick(rowActionId) },
                                    )
                                }
                                row.trailingIcon?.let { iconName ->
                                    Icon(
                                        IconRegistry.resolve(iconName),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                row.trailingText?.let { text ->
                                    Text(
                                        text,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val rowSwitchChecked = row.switchChecked
                                val rowSwitchId = row.switchId
                                if (rowSwitchChecked != null && rowSwitchId != null) {
                                    ExpressiveSwitch(
                                        checked = rowSwitchChecked,
                                        enabled = row.switchEnabled,
                                        onCheckedChange = { onChange(rowSwitchId, LuaValue.Bool(it)) },
                                    )
                                }
                                if (row.trailingChevron) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                                }
                            }
                        else -> Unit
                    }
                },
            )
            row.footer?.let { footer ->
                Box(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(start = SCREEN_PADDING_DP, end = SCREEN_PADDING_DP, bottom = 12.dp)
                ) {
                    RenderNode(footer, onClick, onLongClick, onChange)
                }
            }
        }
    }
}

@Composable
private fun RenderDialog(
    dialog: UiDialog,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    when (dialog) {
        is UiDialog.Confirm ->
            ConfirmDialog(
                title = dialog.title,
                confirmLabel = dialog.confirmLabel,
                dismissLabel = dialog.dismissLabel ?: stringResource(android.R.string.cancel),
                onDismiss = { onClick("${dialog.id}:dismiss") },
                onConfirm = { onClick("${dialog.id}:confirm") },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(dialog.message)
                    dialog.content?.let { RenderNode(it, onClick, onLongClick, onChange) }
                }
            }
        is UiDialog.Alert ->
            AppAlertDialog(
                onDismissRequest = { onClick("${dialog.id}:dismiss") },
                title = { Text(dialog.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        dialog.message?.let { Text(it) }
                        dialog.content?.let { RenderNode(it, onClick, onLongClick, onChange) }
                    }
                },
                dismissButton =
                    if (dialog.actions.isNotEmpty()) {
                        {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                dialog.actions.forEach { action ->
                                    PillButtonQuiet(
                                        onClick = { onClick(action.id) },
                                        enabled = action.enabled,
                                    ) {
                                        Text(action.label)
                                    }
                                }
                            }
                        }
                    } else {
                        null
                    },
                confirmButton = {
                    PillButton(onClick = { onClick("${dialog.id}:confirm") }) { Text(dialog.confirmLabel) }
                },
            )
        is UiDialog.Name ->
            NameDialog(
                title = dialog.title,
                initial = dialog.initial,
                label = dialog.label,
                confirmLabel = dialog.confirmLabel ?: stringResource(android.R.string.ok),
                onDismiss = { onClick("${dialog.id}:dismiss") },
                onConfirm = { name -> onChange("${dialog.id}:confirm", LuaValue.Str(name)) },
            )
        is UiDialog.Progress ->
            ProgressDialog(
                title = dialog.title,
                fraction = dialog.fraction,
                caption = dialog.caption,
                onCancel = if (dialog.cancellable) ({ onClick("${dialog.id}:cancel") }) else null,
            ) {
                dialog.content?.let { RenderNode(it, onClick, onLongClick, onChange) }
            }
        is UiDialog.Done ->
            DoneDialog(
                title = dialog.title,
                onDismiss = { onClick("${dialog.id}:dismiss") },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(dialog.message)
                    dialog.content?.let { RenderNode(it, onClick, onLongClick, onChange) }
                }
            }
        is UiDialog.Cancel ->
            CancelDialog(
                title = dialog.title,
                onDismiss = { onClick("${dialog.id}:dismiss") },
            ) {
                RenderNode(dialog.content, onClick, onLongClick, onChange)
            }
    }
}

private fun mapEmphasis(emphasis: ChipEmphasis): AppChipEmphasis =
    when (emphasis) {
        ChipEmphasis.NONE -> AppChipEmphasis.NONE
        ChipEmphasis.SOFT -> AppChipEmphasis.SOFT
        ChipEmphasis.WARN -> AppChipEmphasis.WARN
        ChipEmphasis.SYSTEM -> AppChipEmphasis.SYSTEM
        ChipEmphasis.USER -> AppChipEmphasis.USER
        ChipEmphasis.HIDDEN -> AppChipEmphasis.HIDDEN
    }

@Composable
private fun resolveToneColor(tone: UiTone): Color =
    when (tone) {
        UiTone.PRIMARY -> MaterialTheme.colorScheme.primary
        UiTone.TERTIARY -> MaterialTheme.colorScheme.tertiary
        UiTone.ERROR -> MaterialTheme.colorScheme.error
    }

@Composable
private fun RenderSparkline(node: UiNode.Sparkline) {
    val colour = resolveToneColor(node.tone)
    val values = node.values
    SegmentedCard {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(node.caption, style = MaterialTheme.typography.titleSmall)
                Text(
                    node.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Canvas(modifier = Modifier.fillMaxWidth().height(96.dp).padding(top = 12.dp)) {
                if (values.size < 2) return@Canvas
                val low = values.min()
                val high = values.max()
                // A flat line is drawn in the middle so it reads as flat rather than a floor.
                val span = (high - low).takeIf { it > 0.5f } ?: 1f
                val stepX = size.width / (values.size - 1)
                fun point(index: Int): Offset {
                    val y = size.height - ((values[index] - low) / span) * size.height
                    return Offset(index * stepX, y.coerceIn(0f, size.height))
                }
                val line =
                    Path().apply {
                        moveTo(point(0).x, point(0).y)
                        for (i in 1 until values.size) lineTo(point(i).x, point(i).y)
                    }
                val area =
                    Path().apply {
                        moveTo(0f, size.height)
                        lineTo(point(0).x, point(0).y)
                        for (i in 1 until values.size) lineTo(point(i).x, point(i).y)
                        lineTo(size.width, size.height)
                        close()
                    }
                drawPath(area, colour.copy(alpha = 0.18f))
                drawPath(line, colour, style = Stroke(width = 2.dp.toPx()))
                drawCircle(colour, radius = 3.dp.toPx(), center = point(0))
                drawCircle(colour, radius = 3.dp.toPx(), center = point(values.size - 1))
            }
        }
    }
}

@Composable
private fun RenderGrid(
    node: UiNode.Grid,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    val cols = node.columns.coerceIn(1, 6)
    val gap = node.spacingDp.dp
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        node.children.chunked(cols).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { child ->
                    Box(modifier = Modifier.weight(1f)) { RenderNode(child, onClick, onLongClick, onChange) }
                }
                repeat((cols - row.size).coerceAtLeast(0)) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun RenderColorSurface(
    node: UiNode.ColorSurface,
    onClick: (String) -> Unit,
    onLongClick: (String) -> Unit,
    onChange: (String, LuaValue) -> Unit,
) {
    val container = node.colorArgb?.let(::Color) ?: MaterialTheme.colorScheme.surfaceContainer
    val content = node.contentColorArgb?.let(::Color) ?: MaterialTheme.colorScheme.onSurface
    val border =
        if (node.borderWidthDp > 0) {
            BorderStroke(
                node.borderWidthDp.dp,
                node.borderColorArgb?.let(::Color) ?: MaterialTheme.colorScheme.primary,
            )
        } else {
            null
        }
    val shape = RoundedCornerShape(node.radiusDp.dp)
    val body: @Composable () -> Unit = {
        Box(modifier = Modifier.padding(node.paddingDp.dp)) {
            RenderNode(node.child, onClick, onLongClick, onChange)
        }
    }
    when (val action = node.action) {
        is SurfaceAction.Selectable ->
            Surface(
                onClick = { onChange(action.id, LuaValue.Str(action.value)) },
                selected = action.selected,
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = container,
                contentColor = content,
                border = border,
                content = body,
            )
        is SurfaceAction.Clickable ->
            Surface(
                onClick = { onClick(action.id) },
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = container,
                contentColor = content,
                border = border,
                content = body,
            )
        SurfaceAction.Static ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = container,
                contentColor = content,
                border = border,
                content = body,
            )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenderDropdown(
    node: UiNode.Dropdown,
    onChange: (String, LuaValue) -> Unit,
) {
    var expanded by remember(node.id) { mutableStateOf(false) }
    val selectedLabel = node.options.firstOrNull { it.value == node.selected }?.label ?: node.selected
    ExposedDropdownMenuBox(
        expanded = expanded && node.enabled,
        onExpandedChange = { if (node.enabled) expanded = it },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            enabled = node.enabled,
            singleLine = true,
            label = node.label?.let { l -> { Text(l) } },
            supportingText = node.supporting?.let { s -> { Text(s) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && node.enabled) },
            shape = MaterialTheme.shapes.medium,
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            modifier =
                Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = node.enabled)
                    .fillMaxWidth(),
        )
        DropdownMenu(
            expanded = expanded && node.enabled,
            onDismissRequest = { expanded = false },
            modifier = Modifier.exposedDropdownSize(),
            border = blackThemeOutline(),
        ) {
            node.options.forEach { option ->
                val isSelected = option.value == node.selected
                DropdownMenuItem(
                    text = { Text(option.label) },
                    trailingIcon =
                        if (isSelected) {
                            { Icon(Icons.Filled.Check, contentDescription = null) }
                        } else {
                            null
                        },
                    onClick = {
                        expanded = false
                        if (!isSelected) onChange(node.id, LuaValue.Str(option.value))
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}

@Composable
private fun RenderSwatchStrip(node: UiNode.SwatchStrip) {
    Row(modifier = Modifier.fillMaxWidth().height(node.heightDp.dp).clip(RoundedCornerShape(node.radiusDp.dp))) {
        node.argbs.forEach { argb ->
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(Color(argb)))
        }
    }
}

@Composable
private fun RenderBadge(node: UiNode.Badge) {
    Box(
        modifier =
            (if (node.fullWidth) Modifier.fillMaxWidth() else Modifier)
                .clip(RoundedCornerShape(node.radiusDp.dp))
                .background(node.bgArgb?.let(::Color) ?: MaterialTheme.colorScheme.primaryContainer)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = node.text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            color = node.fgArgb?.let(::Color) ?: MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

private const val LOG_FOLLOW_SLACK = 3
private const val TEXT_BLOCK_HEIGHT_MAX_DP = 320

@Composable
private fun RenderCodeLog(node: UiNode.CodeLog, onClick: (String) -> Unit) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val lines = node.lines
    val query = node.highlightQuery?.takeIf { it.isNotEmpty() }

    LaunchedEffect(node.scrollToIndex, node.scrollToToken) {
        val target = node.scrollToIndex ?: return@LaunchedEffect
        if (target in lines.indices) {
            listState.animateScrollToItem(target)
        }
    }

    LaunchedEffect(lines.size, node.autoFollow) {
        if (!node.autoFollow || lines.isEmpty()) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (!listState.isScrollInProgress && lastVisible >= lines.size - 1 - LOG_FOLLOW_SLACK) {
            listState.scrollToItem(lines.size - 1)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (lines.isEmpty()) {
            node.emptyText?.let { EmptyMessage(it) }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(lines, key = { _, line -> line.id }) { index, line ->
                    val isActiveMatch = index == node.activeMatchIndex
                    val fg =
                        when (line.tone) {
                            LogLineTone.DEFAULT -> MaterialTheme.colorScheme.onSurface
                            LogLineTone.PRIMARY -> MaterialTheme.colorScheme.primary
                            LogLineTone.TERTIARY -> MaterialTheme.colorScheme.tertiary
                            LogLineTone.ERROR -> MaterialTheme.colorScheme.error
                            LogLineTone.CRASH -> MaterialTheme.colorScheme.onErrorContainer
                            LogLineTone.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    val bg =
                        if (line.tone == LogLineTone.CRASH) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            Color.Transparent
                        }
                    val (matchBg, matchFg) =
                        if (isActiveMatch) {
                            MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                        }
                    val annotated = buildAnnotatedString {
                        if (!line.prefix.isNullOrEmpty()) {
                            append(line.prefix)
                            append("  ")
                        }
                        if (!line.boldTag.isNullOrEmpty()) {
                            val start = length
                            append(line.boldTag)
                            addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
                            append("  ")
                        }
                        val msgStart = length
                        append(line.text)
                        if (query != null) {
                            val haystack = line.text.lowercase()
                            val needle = query.lowercase()
                            var pos = 0
                            while (pos < haystack.length) {
                                val found = haystack.indexOf(needle, pos)
                                if (found < 0) break
                                addStyle(
                                    SpanStyle(background = matchBg, color = matchFg),
                                    msgStart + found,
                                    msgStart + found + needle.length,
                                )
                                pos = found + needle.length
                            }
                        }
                    }
                    val rowMod =
                        Modifier.fillMaxWidth()
                            .background(bg)
                            .then(
                                line.clickableId?.let { clickId ->
                                    Modifier.clickable { onClick(clickId) }
                                } ?: Modifier
                            )
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    val textComposable: @Composable () -> Unit = {
                        Text(
                            text = annotated,
                            modifier = rowMod,
                            color = fg,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    if (node.selectable) {
                        SelectionContainer { textComposable() }
                    } else {
                        textComposable()
                    }
                }
            }
        }
        if (node.showJumpToBottom && listState.canScrollForward && lines.isNotEmpty()) {
            val jumpLabel = node.jumpToBottomLabel ?: stringResource(R.string.shell_jump_to_newest)
            Box(modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                WithTooltip(label = jumpLabel) {
                    SmallFloatingActionButton(
                        onClick = { scope.launch { listState.animateScrollToItem(lines.size - 1) } }
                    ) {
                        Icon(
                            Icons.Rounded.KeyboardDoubleArrowDown,
                            contentDescription = jumpLabel,
                        )
                    }
                }
            }
        }
    }
}

package moe.shizuku.manager.ui

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.HomeRepairService
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.HomeRepairService
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.FloatingToolbarExitDirection
import androidx.compose.material3.FloatingToolbarScrollBehavior
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ext.api.isShizukuRunning
import moe.shizuku.manager.ext.app.ExtensionAppPart
import moe.shizuku.manager.ext.app.ExtensionAppPrompt
import moe.shizuku.manager.ext.app.ExtensionApps
import moe.shizuku.manager.ext.introduction.IntroductionPrompt
import moe.shizuku.manager.ext.introduction.Introductions
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.store.ExtensionSessions
import moe.shizuku.manager.ext.store.ExtensionToolboxItem
import moe.shizuku.manager.ext.store.ExtensionUpdatePrompt
import moe.shizuku.manager.ui.component.TelevisionFocusOutline
import moe.shizuku.manager.ui.component.WatchKeyboardFirstBackHandler
import moe.shizuku.manager.ui.component.televisionFocusShape
import moe.shizuku.manager.ui.screen.AppDetailScreen
import moe.shizuku.manager.ui.screen.AppToggleScreen
import moe.shizuku.manager.ui.screen.AppsScreen
import moe.shizuku.manager.ui.screen.DiscoverExtensionsScreen
import moe.shizuku.manager.ui.screen.ExtensionAppDialog
import moe.shizuku.manager.ui.screen.ExtensionUpdateDialogs
import moe.shizuku.manager.ui.screen.ExtensionUpdatesState
import moe.shizuku.manager.ui.screen.HealthCheckScreen
import moe.shizuku.manager.ui.screen.HidingList
import moe.shizuku.manager.ui.screen.HomeScreen
import moe.shizuku.manager.ui.screen.IntentsScreen
import moe.shizuku.manager.ui.screen.ManageExtensionsScreen
import moe.shizuku.manager.ui.screen.RootAccessScreen
import moe.shizuku.manager.ui.screen.RootPick
import moe.shizuku.manager.ui.screen.SettingsScreen
import moe.shizuku.manager.ui.screen.StealthScreen
import moe.shizuku.manager.ui.screen.TerminalScreen
import moe.shizuku.manager.ui.screen.ToolboxScreen
import moe.shizuku.manager.ui.screen.chooseExtensionApp
import moe.shizuku.manager.ui.theme.LocalAmoledTheme
import moe.shizuku.manager.ui.theme.LocalTelevision
import moe.shizuku.manager.ui.theme.LocalWatch
import moe.shizuku.manager.ui.theme.ShizukuTheme
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** The app's own pages over the tabs; a Toolbox slice's page is its own (ToolboxSlice.Screen). */
enum class Detail(
    /** The hiding list this screen opens. */
    val list: HidingList? = null
) {
    /** The six hiding lists, each reached from the Hiding page in Settings. */
    HIDE_DEVELOPER_OPTIONS(HidingList.HIDE_DEVELOPER_OPTIONS),
    HIDE_USB_DEBUGGING(HidingList.HIDE_USB_DEBUGGING),
    HIDE_WIRELESS_DEBUGGING(HidingList.HIDE_WIRELESS_DEBUGGING),
    HIDE_ACCESSIBILITY(HidingList.HIDE_ACCESSIBILITY),
    HIDE_PRIVATE_DNS(HidingList.HIDE_PRIVATE_DNS),
    HIDE_VPN(HidingList.HIDE_VPN),
    STEALTH,
    TERMINAL,
    INTENTS,
    HEALTH_CHECK;

    companion object {
        fun of(list: HidingList): Detail? = entries.firstOrNull { it.list == list }
    }
}

/** A page opened over the tabs. */
sealed interface Destination {
    data class Core(val detail: Detail) : Destination

    data class Extension(val item: ExtensionToolboxItem) : Destination

    data class AppDetail(val app: UserPackage) : Destination

    data object ManageExtensions : Destination

    data object DiscoverExtensions : Destination

    data class RootAccess(val pick: RootPick) : Destination
}

private const val EXT_KEY_PREFIX = "ext:"
private const val APP_DETAIL_KEY_PREFIX = "appdetail:"
private const val MANAGE_EXT_KEY = "manage_extensions"
private const val DISCOVER_EXT_KEY = "discover_extensions"
private const val ROOT_ACCESS_KEY_PREFIX = "root:"

/** By name and route; a page of a slice this build lacks is dropped. */
private val DestinationsSaver =
    listSaver<List<Destination>, String>(
        save = { destinations ->
            destinations.map {
                when (it) {
                    is Destination.Core -> it.detail.name
                    is Destination.Extension -> EXT_KEY_PREFIX + it.item.route
                    is Destination.AppDetail -> "$APP_DETAIL_KEY_PREFIX${it.app.user.value}:${it.app.packageName}"
                    Destination.ManageExtensions -> MANAGE_EXT_KEY
                    Destination.DiscoverExtensions -> DISCOVER_EXT_KEY
                    is Destination.RootAccess -> ROOT_ACCESS_KEY_PREFIX + it.pick.name
                }
            }
        },
        restore = { keys ->
            keys.mapNotNull { key ->
                when {
                    key == MANAGE_EXT_KEY -> Destination.ManageExtensions
                    key == DISCOVER_EXT_KEY -> Destination.DiscoverExtensions
                    key.startsWith(ROOT_ACCESS_KEY_PREFIX) ->
                        Destination.RootAccess(RootPick.valueOf(key.removePrefix(ROOT_ACCESS_KEY_PREFIX)))
                    key.startsWith(EXT_KEY_PREFIX) -> {
                        val route = key.removePrefix(EXT_KEY_PREFIX)
                        ExtensionHost.findByRoute(route)?.let(Destination::Extension)
                    }
                    key.startsWith(APP_DETAIL_KEY_PREFIX) -> {
                        val rest = key.removePrefix(APP_DETAIL_KEY_PREFIX)
                        val sep = rest.indexOf(':')
                        if (sep > 0) {
                            val uid = rest.substring(0, sep).toIntOrNull()
                            val pkg = rest.substring(sep + 1)
                            if (uid != null && pkg.isNotBlank()) {
                                Destination.AppDetail(UserPackage(UserId(uid), pkg))
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                    }
                    else -> Destination.Core(Detail.valueOf(key))
                }
            }
        },
    )

/** Content is capped and centred on wide windows. */
private val MaxContentWidth = 600.dp

private const val TAB_PAGES = "tab-pages"

/**
 * The tab bar's pill, held above the detail switch so closing a detail does not replay its travel from the left end.
 * [Animatable] so the first placement snaps instead of travelling.
 */
private class TabPill {
    val bounds = mutableStateMapOf<Int, Rect>()
    val left = Animatable(0f)
    val width = Animatable(0f)

    var placed = false
}

private enum class Page(
    @param:StringRes val label: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    HOME(R.string.tab_home, Icons.Filled.Home, Icons.Outlined.Home),
    APPS(R.string.apps, Icons.Filled.AdminPanelSettings, Icons.Outlined.AdminPanelSettings),
    TOOLBOX(R.string.tab_toolbox, Icons.Filled.HomeRepairService, Icons.Outlined.HomeRepairService),
    SETTINGS(R.string.settings, Icons.Filled.Settings, Icons.Outlined.Settings),
}

/** The tabs this build has: no Toolbox when built with `-Pkiri.toolbox=false`. */
private val Tabs = Page.entries.filter { it != TOOLBOX || BuildConfig.TOOLBOX_ENABLED }

private val Page.index: Int
    get() = Tabs.indexOf(this)

private const val WARM_UP_DELAY_MS = 1_500L

private const val APPS_SETTLE_MS = 300L

/** The watch bar's 48dp height plus its 24dp lift off the round display's bottom edge. */
private val WatchBarClearance = 72.dp

@Composable
private fun TabBadge(page: Page, grantedCount: Int) {
    if (page == APPS && grantedCount > 0) {
        // Not the default error red: a count of granted apps is not a problem.
        Badge(containerColor = MaterialTheme.colorScheme.primaryContainer) { Text(grantedCount.toString()) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShizukuApp(
    onRunSetup: () -> Unit,
    openToolRoute: String? = null,
    onOpenToolRouteConsumed: () -> Unit = {},
    initialTabExtensions: Boolean = false,
) {
    ShizukuTheme {
        var alwaysShowNavigationBar by remember {
            mutableStateOf(ShizukuSettings.getAlwaysShowNavigationBar())
        }
        // Without a Surface, LocalContentColor falls back to black on the detail screens.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            TelevisionFocusOutline {
                Column(
                    modifier =
                        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
                ) {
                    // Held above the detail/tabs switch and saveable, so closing a detail or rotating keeps both.
                    // Newest last: one opened from another goes back to it.
                    var details by
                        rememberSaveable(stateSaver = DestinationsSaver) { mutableStateOf(listOf<Destination>()) }
                    val openDetail: (Destination) -> Unit = { details = details + it }
                    val closeDetail: () -> Unit = { details = details.dropLast(1) }
                    val initialIndex = if (initialTabExtensions && Page.TOOLBOX in Tabs) Page.TOOLBOX.index else 0
                    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { Tabs.size })
                    val pill = remember { TabPill() }
                    // Holds the pages' scroll positions while a detail has them out of the composition.
                    val pages = rememberSaveableStateHolder()
                    var tvTab by rememberSaveable { mutableIntStateOf(initialIndex) }
                    // So the TV's tabs, back from a detail, focus the page it was opened from rather than the rail.
                    var tvDetailWasOpen by remember { mutableStateOf(false) }
                    val tvReturn = remember { TelevisionReturn() }
                    val current = details.lastOrNull()
                    val sessions = viewModel<ExtensionSessions>()
                    LaunchedEffect(details) {
                        sessions.keepOnly(details.filterIsInstance<Destination.Extension>().map { it.item.extension })
                    }

                    ExtensionUpdateOffer(visible = current == null) { openDetail(Destination.Extension(it)) }

                    LaunchedEffect(openToolRoute) {
                        val route = openToolRoute ?: return@LaunchedEffect
                        val ext = ExtensionHost.findByRoute("ext:$route") ?: ExtensionHost.findByRoute(route)
                        if (ext != null && ext.extension.enabled) {
                            details = listOf(Destination.Extension(ext))
                        }
                        onOpenToolRouteConsumed()
                    }

                    if (current != null) {
                        SideEffect { tvDetailWasOpen = true }
                        // An extension's screen decides about Back itself, whatever it shows.
                        if (current !is Destination.Extension) WatchKeyboardFirstBackHandler(closeDetail)
                        CenteredContent(
                            // No tab bar under a detail, so it keeps clear of the navigation bar itself; a round
                            // watch has no such inset, so the same band is kept off the curve.
                            modifier =
                                Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                                    .padding(bottom = if (LocalWatch.current) 24.dp else 0.dp)
                        ) {
                            DetailScreen(current, openDetail, closeDetail)
                        }
                    } else if (LocalTelevision.current) {
                        TelevisionTabs(
                            selected = tvTab,
                            onSelect = { tvTab = it },
                            pages = pages,
                            focusPageFirst = tvDetailWasOpen,
                            returnFocus = tvReturn,
                            onOpenDetail = {
                                tvReturn.detail = it
                                openDetail(it)
                            },
                            onRunSetup = onRunSetup,
                        )
                    } else {
                        pages.SaveableStateProvider(TAB_PAGES) {
                            MainTabs(
                                pagerState = pagerState,
                                pill = pill,
                                alwaysShowNavigationBar = alwaysShowNavigationBar,
                                onAlwaysShowNavigationBarChange = {
                                    ShizukuSettings.setAlwaysShowNavigationBar(it)
                                    alwaysShowNavigationBar = it
                                },
                                onOpenDetail = openDetail,
                                onRunSetup = onRunSetup,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Whenever the app comes to the front: offers the apps of extensions that the user was not asked about yet, over the
 * tabs, and looks for newer extensions.
 */
@Composable
private fun ExtensionUpdateOffer(visible: Boolean, onOpen: (ExtensionToolboxItem) -> Unit) {
    if (!BuildConfig.TOOLBOX_ENABLED) return
    val context = LocalContext.current
    val prompt = remember(context) { ExtensionUpdatePrompt(context) }
    val updates = remember { ExtensionUpdatesState() }
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<ExtensionManifest>>(emptyList()) }
    var introduced by remember { mutableStateOf<List<ExtensionToolboxItem>>(emptyList()) }
    LaunchedEffect(context) {
        introduced = withContext(Dispatchers.IO) { Introductions(context).due().map(::ExtensionToolboxItem) }
    }
    LifecycleStartEffect(prompt) {
        val appLook = lifecycleScope.launch { apps = unofferedApps(context) }
        val look = lifecycleScope.launch {
            val found = prompt.offer({ ExtensionHost.store(context).listEffective() }, System.currentTimeMillis())
            if (found.isNotEmpty()) updates.offer(found)
        }
        onStopOrDispose {
            appLook.cancel()
            look.cancel()
        }
    }
    if (!visible) return
    if (introduced.isNotEmpty()) {
        fun finish(turnedOn: ExtensionToolboxItem?) {
            val seen = introduced.map { it.extension.manifest.id }
            // The others stay until the user has answered for each or closes the prompt.
            introduced = if (turnedOn == null) emptyList() else introduced - turnedOn
            scope.launch {
                withContext(Dispatchers.IO) {
                    Introductions(context)
                        .markSeen(if (turnedOn == null) seen else listOf(turnedOn.extension.manifest.id))
                    turnedOn?.let { ExtensionHost.setExtensionEnabled(context, it.extension, true) }
                }
                val on = turnedOn?.let { ExtensionHost.find(it.extension.manifest.id) }
                if (on != null && introduced.isEmpty()) onOpen(ExtensionToolboxItem(on))
            }
        }
        IntroductionPrompt(introduced, onTurnOn = ::finish, onDismiss = { finish(null) })
    } else if (apps.isEmpty()) {
        ExtensionUpdateDialogs(updates, onFailed = prompt::handBack)
    } else {
        fun answer(chosen: Map<ExtensionId, Set<ExtensionAppPart>>) {
            val offered = apps
            apps = emptyList()
            scope.launch { offered.forEach { chooseExtensionApp(context, it, chosen[it.id].orEmpty()) } }
        }
        ExtensionAppDialog(apps, onDismiss = { answer(emptyMap()) }, onConfirm = ::answer)
    }
}

/** Only while Shizuku runs, which installs what is chosen without Android asking for each one again. */
private suspend fun unofferedApps(context: Context): List<ExtensionManifest> =
    withContext(Dispatchers.IO) {
        if (!isShizukuRunning()) return@withContext emptyList()
        ExtensionAppPrompt(context)
            .unasked(ExtensionHost.store(context).listEffective())
            .map { it.manifest }
            .filter { ExtensionApps.parts(context, it).isEmpty() }
    }

@Composable
private fun DetailScreen(
    destination: Destination,
    openDetail: (Destination) -> Unit,
    closeDetail: () -> Unit,
) {
    when (destination) {
        is Destination.Extension ->
            destination.item.Screen(
                onBack = closeDetail,
                onOpenAppDetail = { openDetail(Destination.AppDetail(it)) },
                onOpenExtension = { openDetail(Destination.Extension(it)) },
            )
        is Destination.AppDetail ->
            AppDetailScreen(
                app = destination.app,
                bottomPadding = 0.dp,
                onBack = closeDetail,
                onChanged = {},
            )
        Destination.ManageExtensions -> ManageExtensionsScreen(onBack = closeDetail)
        Destination.DiscoverExtensions -> DiscoverExtensionsScreen(onBack = closeDetail)
        is Destination.RootAccess -> RootAccessScreen(destination.pick, onBack = closeDetail)
        is Destination.Core ->
            when (val detail = destination.detail) {
                HIDE_DEVELOPER_OPTIONS,
                HIDE_USB_DEBUGGING,
                HIDE_WIRELESS_DEBUGGING,
                HIDE_ACCESSIBILITY,
                HIDE_PRIVATE_DNS,
                HIDE_VPN ->
                    AppToggleScreen(feature = requireNotNull(detail.list), bottomPadding = 0.dp, onBack = closeDetail)
                STEALTH -> StealthScreen(onBack = closeDetail)
                TERMINAL -> TerminalScreen(onBack = closeDetail)
                INTENTS -> IntentsScreen(onBack = closeDetail)
                HEALTH_CHECK -> HealthCheckScreen(onBack = closeDetail)
            }
    }
}

@Composable
private fun CenteredContent(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier =
                Modifier
                    // Before fillMaxWidth, which sets min == max and would defeat the cap.
                    .widthIn(max = MaxContentWidth)
                    .fillMaxWidth()
                    .fillMaxHeight()
        ) {
            content()
        }
    }
}

internal enum class BackAction {
    GO_HOME,
    EXIT,
    SHOW_HINT,
}

/** Back is not a history: any tab goes Home, and from Home a second press within [windowMs] leaves the app. */
internal fun backAction(
    page: Int,
    lastBackAt: Long,
    now: Long,
    windowMs: Long = 2_000L,
): BackAction =
    when {
        page != 0 -> GO_HOME
        lastBackAt != 0L && now - lastBackAt in 0L..windowMs -> EXIT
        else -> SHOW_HINT
    }

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MainTabs(
    pagerState: PagerState,
    pill: TabPill,
    alwaysShowNavigationBar: Boolean,
    onAlwaysShowNavigationBarChange: (Boolean) -> Unit,
    onOpenDetail: (Destination) -> Unit,
    onRunSetup: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    MainBackHandler(pagerState)

    // The app lists are expensive to read, so they read themselves shortly after launch, while nothing is touched,
    // rather than during a swipe or on first visit.
    var warmUp by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(WARM_UP_DELAY_MS)
        warmUp = true
    }

    var grantedCount by remember { mutableIntStateOf(0) }

    val scrollBehavior =
        if (alwaysShowNavigationBar) {
            null
        } else {
            FloatingToolbarDefaults.exitAlwaysScrollBehavior(exitDirection = FloatingToolbarExitDirection.Bottom)
        }
    // A constant, not the bar's measured height: feeding that back re-laid out every page mid-animation.
    val navigationBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomPadding =
        if (LocalWatch.current) {
            WatchBarClearance + navigationBottom
        } else {
            FloatingToolbarDefaults.ContainerSize + FloatingToolbarDefaults.ScreenOffset + navigationBottom
        }

    Box(
        modifier =
            Modifier.fillMaxSize().then(if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior) else Modifier)
    ) {
        CenteredContent(
            // On a watch the viewport stops above the pill, so nothing at a page's end hides behind it.
            modifier =
                if (LocalWatch.current) {
                    Modifier.padding(bottom = bottomPadding)
                } else {
                    Modifier
                }
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                // Every page stays composed, so the warm-up reaches them and a tab keeps its contents.
                beyondViewportPageCount = Tabs.size,
            ) { page ->
                PhonePage(
                    page = Tabs[page],
                    active = page == pagerState.settledPage,
                    warmUp = warmUp,
                    bottomPadding = bottomPadding,
                    onGrantedCount = { grantedCount = it },
                    onOpenDetail = onOpenDetail,
                    onRunSetup = onRunSetup,
                    alwaysShowNavigationBar = alwaysShowNavigationBar,
                    onAlwaysShowNavigationBarChange = onAlwaysShowNavigationBarChange,
                )
            }
        }

        if (LocalWatch.current) {
            WatchTabBar(
                pagerState = pagerState,
                grantedCount = grantedCount,
                onSelect = { index ->
                    if (index != pagerState.currentPage) {
                        scope.launch { pagerState.scrollToPage(index) }
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else {
            PhoneTabBar(
                pagerState = pagerState,
                pill = pill,
                scrollBehavior = scrollBehavior,
                grantedCount = grantedCount,
                onSelect = { index -> scope.launch { pagerState.scrollToPage(index) } },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainBackHandler(pagerState: PagerState) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? Activity

    // A page's own back handler is composed inside this one, so it answers first.
    var lastBackAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(pagerState.settledPage) {
        lastBackAt = 0L
    }

    val keyboardController = LocalSoftwareKeyboardController.current
    val imeVisible = LocalWatch.current && WindowInsets.isImeVisible
    BackHandler {
        if (imeVisible) {
            keyboardController?.hide()
            return@BackHandler
        }
        val now = SystemClock.elapsedRealtime()
        when (backAction(pagerState.currentPage, lastBackAt, now)) {
            GO_HOME -> {
                lastBackAt = 0L
                scope.launch { pagerState.animateScrollToPage(Page.HOME.index) }
            }
            EXIT -> activity?.finish()
            SHOW_HINT -> {
                lastBackAt = now
                Toast.makeText(context, R.string.toast_press_back_again, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/** [active] is the settled page, so a page half dragged in does not start reading every installed package. */
@Composable
private fun PhonePage(
    page: Page,
    active: Boolean,
    warmUp: Boolean,
    bottomPadding: Dp,
    onGrantedCount: (Int) -> Unit,
    onOpenDetail: (Destination) -> Unit,
    onRunSetup: () -> Unit,
    alwaysShowNavigationBar: Boolean,
    onAlwaysShowNavigationBarChange: (Boolean) -> Unit,
) {
    when (page) {
        HOME ->
            HomeScreen(
                bottomPadding = bottomPadding,
                onPickRoot = { onOpenDetail(Destination.RootAccess(RootPick.START)) },
            )
        APPS ->
            AppsScreen(
                bottomPadding = bottomPadding,
                active = active,
                warmUp = warmUp,
                onGrantedCount = onGrantedCount,
            )
        TOOLBOX ->
            ToolboxScreen(
                bottomPadding = bottomPadding,
                active = active,
                onOpenExtension = { onOpenDetail(Destination.Extension(it)) },
                onManageExtensions = { onOpenDetail(Destination.ManageExtensions) },
                onDiscoverExtensions = { onOpenDetail(Destination.DiscoverExtensions) },
            )
        SETTINGS ->
            SettingsScreen(
                bottomPadding = bottomPadding,
                onOpenDetail = { onOpenDetail(Destination.Core(it)) },
                onPickRoot = { onOpenDetail(Destination.RootAccess(RootPick.METHOD)) },
                onRunSetup = onRunSetup,
                showNavigationBarSetting = true,
                alwaysShowNavigationBar = alwaysShowNavigationBar,
                onAlwaysShowNavigationBarChange = onAlwaysShowNavigationBarChange,
            )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PhoneTabBar(
    pagerState: PagerState,
    pill: TabPill,
    scrollBehavior: FloatingToolbarScrollBehavior?,
    grantedCount: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The fade is the bar's, so it leaves with it; a gradient because a blur re-renders the page every frame.
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                // Before the insets, so the fade reaches the screen's bottom edge.
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to MaterialTheme.colorScheme.background,
                    )
                )
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = FloatingToolbarDefaults.ScreenOffset),
        contentAlignment = Alignment.TopCenter,
    ) {
        // The bar hides by its own height but stands off the gesture area; clipping cuts the strip that would show.
        Box(
            modifier = Modifier.fillMaxWidth().clipToBounds(),
            contentAlignment = Alignment.Center,
        ) {
            // One pill that travels reads as a move; a container colour swapping tabs reads as a flicker.
            val selectedBounds = pill.bounds[pagerState.currentPage]
            val pillSpec =
                spring<Float>(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessLow,
                )
            LaunchedEffect(selectedBounds) {
                val bounds = selectedBounds ?: return@LaunchedEffect
                if (pill.placed) {
                    launch { pill.left.animateTo(bounds.left, pillSpec) }
                    launch { pill.width.animateTo(bounds.width, pillSpec) }
                } else {
                    pill.left.snapTo(bounds.left)
                    pill.width.snapTo(bounds.width)
                    pill.placed = true
                }
            }
            val pillColor = MaterialTheme.colorScheme.secondaryContainer

            HorizontalFloatingToolbar(
                expanded = true,
                modifier = Modifier,
                contentPadding = PaddingValues(0.dp),
                scrollBehavior = scrollBehavior,
            ) {
                Row(
                    modifier =
                        Modifier.heightIn(min = FloatingToolbarDefaults.ContainerSize)
                            .then(
                                if (LocalAmoledTheme.current) {
                                    Modifier.border(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                        shape = FloatingToolbarDefaults.ContainerShape,
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .padding(FloatingToolbarDefaults.ContentPadding)
                            // Last, so this draws in the space the tabs' measured bounds are in.
                            .drawWithContent {
                                val bounds = selectedBounds
                                val left = pill.left.value
                                val width = pill.width.value
                                if (bounds != null && width > 0f) {
                                    drawRoundRect(
                                        color = pillColor,
                                        topLeft = Offset(left, bounds.top),
                                        size = Size(width, bounds.height),
                                        cornerRadius = CornerRadius(bounds.height / 2f),
                                    )
                                }
                                drawContent()
                            },
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Tabs.forEach { tab ->
                        val index = tab.index
                        val selected = pagerState.currentPage == index
                        // Animated, not flipped with the checked state: the pill is still travelling then.
                        val iconColor by
                            animateColorAsState(
                                targetValue =
                                    if (selected) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Color>(),
                                label = "tabIconColor",
                            )
                        ToggleButton(
                            checked = selected,
                            modifier =
                                Modifier.onGloballyPositioned {
                                    pill.bounds[index] = it.boundsInParent()
                                },
                            // onSelect jumps rather than scrolls: the pager composes the pages it scrolls past.
                            onCheckedChange = { if (!selected) onSelect(index) },
                            shapes =
                                ToggleButtonShapes(
                                    shape = CircleShape,
                                    pressedShape = CircleShape,
                                    checkedShape = CircleShape,
                                ),
                            colors =
                                ToggleButtonDefaults.colors(
                                    containerColor = Color.Transparent,
                                    contentColor = iconColor,
                                    checkedContainerColor = Color.Transparent,
                                    checkedContentColor = iconColor,
                                ),
                        ) {
                            // Icons only: a label growing out of the selected tab would resize the bar.
                            BadgedBox(badge = { TabBadge(tab, grantedCount) }) {
                                Crossfade(
                                    targetState = selected,
                                    animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>(),
                                    label = "tabIcon",
                                ) { isSelected ->
                                    Icon(
                                        if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.label),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The phone's toolbar outgrows a round watch, so a 216dp pill with 36dp targets that never scrolls away. */
@Composable
private fun WatchTabBar(
    pagerState: PagerState,
    grantedCount: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                // Above the pager in hit testing too, or a tap can land on the row under the pill.
                .zIndex(1f)
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                .padding(bottom = 24.dp)
                .width(216.dp)
                .height(48.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tabs.forEach { tab ->
                val index = tab.index
                val selected = pagerState.currentPage == index
                Box(
                    modifier =
                        Modifier.size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
                            )
                            .clickable { if (!selected) onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    BadgedBox(badge = { TabBadge(tab, grantedCount) }) {
                        Icon(
                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                            contentDescription = stringResource(tab.label),
                            modifier = Modifier.size(20.dp),
                            tint =
                                if (selected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                }
            }
        }
    }
}

/** TV overscan: about five percent of a 960x540dp screen is safe to lose at each edge. */
private val TelevisionSafeHorizontal = 48.dp
private val TelevisionSafeVertical = 27.dp

/**
 * Whether the TV's focus belongs to the page or the rail. When a page removes the focused item, the platform drops
 * focus on the rail; focus that arrives there without being sent (left, or back) is handed back to the page.
 */
@Stable
private class TelevisionFocusState(private val scope: CoroutineScope, private val page: FocusRequester) {
    var pageFocused by mutableStateOf(false)
        private set

    var leavingPage = false
    private var focusOnPage = false

    fun returnToPage() {
        scope.launch {
            // Two frames: one for the old item to go, one for what replaces it.
            withFrameNanos {}
            withFrameNanos {}
            // A page with nothing focusable gives the rail the focus for good.
            if (focusOnPage && !pageFocused && !page.requestFocus()) focusOnPage = false
        }
    }

    fun railFocused(select: () -> Unit) {
        if (focusOnPage && !leavingPage) {
            returnToPage()
        } else {
            focusOnPage = false
            select()
        }
        leavingPage = false
    }

    fun pageFocusChanged(hasFocus: Boolean) {
        pageFocused = hasFocus
        if (hasFocus) {
            focusOnPage = true
        } else if (focusOnPage) {
            // Lost to nothing; focus sent to the rail on purpose has already cleared focusOnPage.
            returnToPage()
        }
    }

    /**
     * A frame for the item that opened the detail to reclaim focus (see televisionReturnFocus), then the claim ends.
     */
    suspend fun focusPageFirst(returnFocus: TelevisionReturn, rail: FocusRequester) {
        focusOnPage = true
        withFrameNanos {}
        returnFocus.detail = null
        if (!pageFocused && !page.requestFocus()) rail.requestFocus()
    }
}

/**
 * A rail on the left, always one press away, instead of the floating bar. Only the selected page is composed, because
 * the D-pad can walk focus into any composed page; each page's state is kept under its own key in [pages].
 */
@Composable
private fun TelevisionTabs(
    selected: Int,
    onSelect: (Int) -> Unit,
    pages: SaveableStateHolder,
    focusPageFirst: Boolean,
    returnFocus: TelevisionReturn,
    onOpenDetail: (Destination) -> Unit,
    onRunSetup: () -> Unit,
) {
    var grantedCount by remember { mutableIntStateOf(0) }
    val railItems = remember { List(Tabs.size) { FocusRequester() } }
    val page = remember { FocusRequester() }

    // The tab follows the focus, so Apps starts its uncancellable package read only once focus settles on it.
    var appsActive by remember { mutableStateOf(false) }
    LaunchedEffect(selected) {
        appsActive = false
        if (selected == Page.APPS.index) {
            delay(APPS_SETTLE_MS)
            appsActive = true
        }
    }

    val scope = rememberCoroutineScope()
    val focus = remember { TelevisionFocusState(scope, page) }

    // Somewhere for focus to start: the open tab, or the page when a detail opened from it has closed.
    LaunchedEffect(Unit) {
        withFrameNanos {}
        if (focusPageFirst) focus.focusPageFirst(returnFocus, railItems[selected])
        else railItems[selected].requestFocus()
    }

    // Back from a page goes to the rail first; a page's own back handler is composed later, so it still wins.
    BackHandler(enabled = focus.pageFocused) {
        focus.leavingPage = true
        railItems[selected].requestFocus()
    }

    Row(modifier = Modifier.fillMaxSize().padding(vertical = TelevisionSafeVertical)) {
        NavigationRail(
            modifier =
                Modifier.fillMaxHeight()
                    .padding(start = TelevisionSafeHorizontal - 24.dp)
                    // Only left and right cross between rail and page, landing on the open tab or the page's first
                    // item.
                    .focusProperties {
                        onEnter = {
                            if (requestedFocusDirection == FocusDirection.Left) focus.leavingPage = true
                            railItems[selected].requestFocus()
                        }
                        onExit = {
                            when {
                                requestedFocusDirection.isVertical -> cancelFocusChange()
                                requestedFocusDirection == FocusDirection.Right -> page.requestFocus()
                            }
                        }
                    }
                    .focusGroup(),
            containerColor = Color.Transparent,
        ) {
            Spacer(modifier = Modifier.weight(1f))
            Tabs.forEach { tab ->
                val index = tab.index
                val isSelected = selected == index
                NavigationRailItem(
                    selected = isSelected,
                    onClick = { onSelect(index) },
                    // A tab opens as focus reaches it; no outline, since the pill already marks the focused tab.
                    modifier =
                        Modifier.focusRequester(railItems[index])
                            .onFocusChanged { if (it.isFocused) focus.railFocused { onSelect(index) } }
                            .televisionFocusShape(null),
                    icon = {
                        BadgedBox(badge = { TabBadge(tab, grantedCount) }) {
                            Icon(
                                if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                contentDescription = null,
                            )
                        }
                    },
                    label = { Text(stringResource(tab.label)) },
                )
            }
            Spacer(modifier = Modifier.weight(1f))
        }

        CenteredContent(
            modifier =
                Modifier.weight(1f)
                    .padding(end = TelevisionSafeHorizontal)
                    .onFocusChanged { focus.pageFocusChanged(it.hasFocus) }
                    .focusRequester(page)
                    .focusProperties {
                        onExit = { if (requestedFocusDirection.isVertical) cancelFocusChange() }
                    }
                    .focusGroup()
        ) {
            pages.SaveableStateProvider("$TAB_PAGES-$selected") {
                CompositionLocalProvider(LocalTelevisionReturn provides returnFocus) {
                    TelevisionPage(
                        page = Tabs[selected],
                        appsActive = appsActive,
                        onGrantedCount = { grantedCount = it },
                        onOpenDetail = onOpenDetail,
                        onRunSetup = onRunSetup,
                    )
                }
            }
        }
    }
}

@Composable
private fun TelevisionPage(
    page: Page,
    appsActive: Boolean,
    onGrantedCount: (Int) -> Unit,
    onOpenDetail: (Destination) -> Unit,
    onRunSetup: () -> Unit,
) {
    when (page) {
        HOME ->
            HomeScreen(
                bottomPadding = 0.dp,
                onPickRoot = { onOpenDetail(Destination.RootAccess(RootPick.START)) },
            )
        APPS ->
            AppsScreen(
                bottomPadding = 0.dp,
                active = appsActive,
                warmUp = false,
                onGrantedCount = onGrantedCount,
            )
        TOOLBOX ->
            ToolboxScreen(
                bottomPadding = 0.dp,
                onOpenExtension = { onOpenDetail(Destination.Extension(it)) },
                onManageExtensions = { onOpenDetail(Destination.ManageExtensions) },
                onDiscoverExtensions = { onOpenDetail(Destination.DiscoverExtensions) },
            )
        SETTINGS ->
            SettingsScreen(
                bottomPadding = 0.dp,
                onOpenDetail = { onOpenDetail(Destination.Core(it)) },
                onPickRoot = { onOpenDetail(Destination.RootAccess(RootPick.METHOD)) },
                onRunSetup = onRunSetup,
            )
    }
}

/** The detail the TV tabs last opened, until the item that opened it has had its chance to take focus back. */
private class TelevisionReturn {
    var detail: Destination? = null
}

private val LocalTelevisionReturn = staticCompositionLocalOf<TelevisionReturn?> { null }

@Composable
fun Modifier.televisionReturnFocus(detail: Detail): Modifier = televisionReturnFocus(Destination.Core(detail))

/** On a TV, focus comes back to this item when the [detail] it opened closes. Put it before the clickable. */
@Composable
fun Modifier.televisionReturnFocus(detail: Destination): Modifier {
    val target = LocalTelevisionReturn.current ?: return this
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        if (target.detail == detail) {
            target.detail = null
            requester.requestFocus()
        }
    }
    return focusRequester(requester)
}

private val FocusDirection.isVertical: Boolean
    get() = this == FocusDirection.Up || this == FocusDirection.Down

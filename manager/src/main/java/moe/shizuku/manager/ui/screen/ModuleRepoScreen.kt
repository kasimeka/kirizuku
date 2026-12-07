package moe.shizuku.manager.ui.screen

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.module.AdbModuleManager
import moe.shizuku.manager.module.ModuleCatalog
import moe.shizuku.manager.module.ModuleRepo
import moe.shizuku.manager.module.ModuleSettings
import moe.shizuku.manager.module.Release
import moe.shizuku.manager.ui.component.BackButton
import moe.shizuku.manager.ui.component.IconAction
import moe.shizuku.manager.ui.component.IconMenu
import moe.shizuku.manager.ui.component.RefreshBox
import moe.shizuku.manager.ui.component.ScrollToTopButton
import moe.shizuku.manager.ui.component.TelevisionRefreshButton
import moe.shizuku.manager.ui.component.cardOutlineBorder
import moe.shizuku.manager.ui.component.televisionEnterOnRight
import moe.shizuku.manager.ui.component.televisionTextInput
import moe.shizuku.manager.ui.component.watchTopAppBarInsets
import moe.shizuku.manager.utils.CustomTabsHelper

/** Modules found by their GitHub topic, drawn as KernelSU-Next's Module Repo screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModuleRepoScreen(
    installedKeys: Set<String>,
    onBack: () -> Unit,
    onInstalled: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var repos by remember { mutableStateOf<List<ModuleRepo>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(RepoOrder.load()) }
    var sortDialog by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var releases by remember { mutableStateOf<Map<String, Release?>>(emptyMap()) }
    var installing by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        error = null
        runCatching { ModuleCatalog.modules() }.onSuccess { repos = it }.onFailure { error = it.message }
    }

    LaunchedEffect(Unit) { load() }

    val all = repos ?: emptyList()

    val shown =
        remember(all, query, sort) {
            val matched =
                if (query.isBlank()) {
                    all
                } else {
                    all.filter { repo ->
                        repo.fullName.contains(query, ignoreCase = true) ||
                            repo.name.contains(query, ignoreCase = true) ||
                            repo.description.contains(query, ignoreCase = true) ||
                            (repo.owner?.login?.contains(query, ignoreCase = true) == true)
                    }
                }

            matched.sortedWith(sort.comparator)
        }

    val refresh: () -> Unit = {
        refreshing = true
        scope.launch {
            load()
            refreshing = false
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                if (searching) {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().televisionTextInput(TextFieldDefaults.shape),
                        placeholder = { Text(stringResource(R.string.modules_search)) },
                        singleLine = true,
                        colors =
                            TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                    )
                } else {
                    Text(stringResource(R.string.find_modules))
                }
            },
            windowInsets = watchTopAppBarInsets(),
            navigationIcon = {
                BackButton(onClick = onBack)
            },
            actions = {
                TelevisionRefreshButton(refreshing, refresh)
                if (searching) {
                    IconAction(Icons.Filled.Close, contentDescription = null) {
                        searching = false
                        query = ""
                    }
                } else {
                    IconAction(Icons.Outlined.Search, contentDescription = stringResource(R.string.modules_search)) {
                        searching = true
                    }

                    IconMenu(
                        icon = Icons.Filled.Sort,
                        contentDescription = stringResource(R.string.sort),
                        expanded = sortDialog,
                        onExpandedChange = { sortDialog = it },
                    ) {
                        RepoOrder.entries.forEach { order ->
                            RepoSortChoice(order.label, sort == order) { sort = order.saved() }
                        }
                    }
                }
            },
        )

        when {
            repos == null && error == null -> RepoLoading()

            all.isEmpty() && error != null -> RepoError(onRetry = { scope.launch { load() } })

            else -> {
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    val listState = rememberLazyListState()
                    RefreshBox(
                        isRefreshing = refreshing,
                        onRefresh = refresh,
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            items(shown.size) { index ->
                                val repo = shown[index]

                                ModuleRepoCard(
                                    repo = repo,
                                    release = releases[repo.fullName],
                                    installed = ModuleSettings.installedMatch(installedKeys, repo),
                                    installing = installing == repo.fullName,
                                    onLoadRelease = {
                                        if (!releases.containsKey(repo.fullName)) {
                                            scope.launch {
                                                val release =
                                                    runCatching {
                                                            ModuleCatalog.latestRelease(repo.fullName)
                                                        }
                                                        .getOrNull()
                                                releases = releases + (repo.fullName to release)
                                            }
                                        }
                                    },
                                    onOpen = { CustomTabsHelper.launchUrlOrCopy(context, repo.htmlUrl) },
                                    onInstall = { zipUrl ->
                                        installing = repo.fullName
                                        scope.launch {
                                            runCatching {
                                                    AdbModuleManager.install(
                                                        context,
                                                        ModuleCatalog.download(zipUrl),
                                                        source = repo.fullName,
                                                    )
                                                }
                                                .onSuccess { onInstalled() }
                                                .onFailure {
                                                    Toast.makeText(context, it.message, Toast.LENGTH_LONG).show()
                                                }
                                            installing = null
                                        }
                                    },
                                )
                            }
                        }
                    }

                    ScrollToTopButton(
                        listState = listState,
                        bottomPadding = 16.dp,
                        modifier = Modifier.align(Alignment.BottomEnd),
                    )
                }
            }
        }
    }
}

/** The picture sits behind at 18% and fades into the surface, as on their card. */
@Composable
private fun ModuleRepoCard(
    repo: ModuleRepo,
    release: Release?,
    installed: Boolean,
    installing: Boolean,
    onLoadRelease: () -> Unit,
    onOpen: () -> Unit,
    onInstall: (String) -> Unit,
) {
    // Fetched on appear, as their card shows the version; the callback is idempotent.
    LaunchedEffect(repo.fullName) { onLoadRelease() }

    val zip = release?.moduleZip

    Card(
        modifier =
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .televisionEnterOnRight()
                .clickable(onClick = onOpen),
        shape = MaterialTheme.shapes.large,
        border = cardOutlineBorder(),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            RepoBanner(url = repo.avatarUrl)

            Column(modifier = Modifier.padding(22.dp, 18.dp, 22.dp, 12.dp)) {
                Text(
                    text = repo.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        stringResource(
                            R.string.modules_repo_by_author,
                            repo.owner?.login.orEmpty(),
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (repo.description.isNotEmpty()) {
                    Text(
                        text = repo.description,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (installed) {
                        RepoLabel(
                            text = stringResource(R.string.installed),
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    RepoLabel(
                        text = repo.stars.toString(),
                        icon = Icons.Filled.Star,
                        container = MaterialTheme.colorScheme.tertiaryContainer,
                        content = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                    repo.language
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { language ->
                            RepoLabel(text = language)
                        }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.modules_repo_latest_version),
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            text =
                                when {
                                    release == null -> stringResource(R.string.modules_repo_loading)
                                    release.tag.isNotEmpty() -> release.tag
                                    else -> stringResource(R.string.catalog_no_release)
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Button(
                        onClick = { zip?.let { onInstall(it.url) } },
                        modifier = Modifier.defaultMinSize(52.dp, 32.dp),
                        enabled = zip != null && !installing,
                        shape = ButtonDefaults.textShape,
                        contentPadding = ButtonDefaults.TextButtonContentPadding,
                    ) {
                        if (installing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(7.dp))
                        Text(
                            text =
                                stringResource(
                                    if (installing) {
                                        R.string.modules_catalog_installing
                                    } else {
                                        R.string.install
                                    }
                                ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

/** Drawn against the card's box rather than sizing it. */
@Composable
private fun BoxScope.RepoBanner(url: String?) {
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect

        bitmap =
            runCatching {
                    val bytes = ModuleCatalog.download(url)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
                .getOrNull()
    }

    val image = bitmap ?: return

    Box(modifier = Modifier.matchParentSize()) {
        Image(
            bitmap = image,
            contentDescription = null,
            modifier = Modifier.matchParentSize().background(MaterialTheme.colorScheme.surface),
            contentScale = ContentScale.Crop,
            alpha = 0.18f,
        )
        Box(
            modifier =
                Modifier.matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors =
                                listOf(
                                    MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                                    MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                )
                        )
                    )
        )
    }
}

@Composable
private fun RepoLabel(
    text: String,
    icon: ImageVector? = null,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(8.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let {
                Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(text = text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun RepoLoading() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun RepoError(onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.modules_repo_error),
            style = MaterialTheme.typography.titleMedium,
        )
        Button(
            onClick = onRetry,
            modifier = Modifier.padding(top = 16.dp),
        ) {
            Text(stringResource(R.string.retry))
        }
    }
}

/** Kept under its own keys, apart from the installed list's order. */
private enum class RepoOrder(
    val key: String,
    @param:StringRes val label: Int,
    val comparator: Comparator<ModuleRepo>,
) {
    A_TO_Z(ModuleSettings.REPO_SORT_A_TO_Z, R.string.modules_sort_a_to_z, compareBy { it.name.lowercase() }),
    Z_TO_A(ModuleSettings.REPO_SORT_Z_TO_A, R.string.modules_sort_z_to_a, compareByDescending { it.name.lowercase() }),
    STARS_LOW_TO_HIGH(
        ModuleSettings.REPO_SORT_STARS_LOW_TO_HIGH,
        R.string.modules_repo_sort_stars_low_to_high,
        compareBy { it.stars },
    ),
    STARS_HIGH_TO_LOW(
        ModuleSettings.REPO_SORT_STARS_HIGH_TO_LOW,
        R.string.modules_repo_sort_stars_high_to_low,
        compareByDescending { it.stars },
    );

    fun saved(): RepoOrder {
        entries.forEach { ModuleSettings.setSortFlag(it.key, it == this) }
        return this
    }

    companion object {
        private val precedence = listOf(Z_TO_A, STARS_LOW_TO_HIGH, STARS_HIGH_TO_LOW)

        fun load(): RepoOrder = precedence.firstOrNull { ModuleSettings.sortFlag(it.key) } ?: A_TO_Z
    }
}

@Composable
private fun RepoSortChoice(@StringRes label: Int, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        trailingIcon = { Checkbox(checked = selected, onCheckedChange = null) },
        onClick = onClick,
    )
}

package yokai.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yokai.desktop.DesktopAppContainer

@Composable
fun SourcesScreen(
    container: DesktopAppContainer,
    onOpenSource: (Long) -> Unit,
    onGoExtensions: () -> Unit,
) {
    val sources by container.repoManager.loadedSources.collectAsState()
    var filterQuery by remember { mutableStateOf("") }
    var settingsSource by remember { mutableStateOf<ConfigurableSource?>(null) }

    val filtered = remember(sources, filterQuery) {
        if (filterQuery.isBlank()) {
            sources
        } else {
            sources.filter {
                it.name.contains(filterQuery, ignoreCase = true) ||
                    it.lang.contains(filterQuery, ignoreCase = true)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Sources", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "${sources.size} installed & trusted source(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                placeholder = { Text("Filter sources...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.width(260.dp),
            )
        }

        Spacer(Modifier.height(16.dp))

        if (sources.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No sources loaded yet", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Install and trust an extension on the Extensions screen to start browsing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onGoExtensions) {
                        Icon(Icons.Outlined.Extension, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open Extensions")
                    }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filtered, key = { it.id }) { source ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenSource(source.id) },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(source.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                val subtitle = buildString {
                                    append("Language: ${source.lang}")
                                    if (source is HttpSource) append(" • ${source.baseUrl}")
                                }
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (source is ConfigurableSource) {
                                    IconButton(onClick = { settingsSource = source }) {
                                        Icon(Icons.Outlined.Settings, contentDescription = "Source settings")
                                    }
                                }
                                Button(onClick = { onOpenSource(source.id) }) {
                                    Text("Browse")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    settingsSource?.let { src ->
        SourceSettingsDialog(
            container = container,
            source = src,
            onDismiss = { settingsSource = null },
        )
    }
}

private enum class BrowseMode { POPULAR, LATEST, SEARCH }

@Composable
fun BrowseSourceScreen(
    container: DesktopAppContainer,
    sourceId: Long,
    initialQuery: String,
    onBack: () -> Unit,
    onOpenManga: (Long) -> Unit,
) {
    val source: CatalogueSource? = container.repoManager.sourceById(sourceId)
    if (source == null) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
            }
            Text("Source #$sourceId is not currently loaded.", color = MaterialTheme.colorScheme.error)
        }
        return
    }

    val scope = rememberCoroutineScope()
    var mode by remember(sourceId) {
        mutableStateOf(if (initialQuery.isNotBlank()) BrowseMode.SEARCH else BrowseMode.POPULAR)
    }
    var searchQuery by remember(sourceId) { mutableStateOf(initialQuery) }
    var page by remember(sourceId) { mutableIntStateOf(1) }
    var hasNextPage by remember(sourceId) { mutableStateOf(false) }
    var results by remember(sourceId) { mutableStateOf<List<SManga>>(emptyList()) }
    var isLoading by remember(sourceId) { mutableStateOf(false) }
    var errorMessage by remember(sourceId) { mutableStateOf<String?>(null) }
    var showFilters by remember(sourceId) { mutableStateOf(false) }
    var showSettings by remember(sourceId) { mutableStateOf(false) }
    var isOpeningWebView by remember(sourceId) { mutableStateOf(false) }
    var filterRevision by remember(sourceId) { mutableIntStateOf(0) }

    val filterList = remember(sourceId) {
        runCatching { source.getFilterList() }.getOrElse { FilterList() }
    }

    fun loadPage(targetPage: Int, targetMode: BrowseMode = mode) {
        scope.launch {
            isLoading = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    when (targetMode) {
                        BrowseMode.POPULAR -> source.getPopularManga(targetPage)
                        BrowseMode.LATEST -> source.getLatestUpdates(targetPage)
                        BrowseMode.SEARCH -> source.getSearchManga(targetPage, searchQuery, filterList)
                    }
                }
            }.onSuccess { mangasPage ->
                results = if (targetPage == 1) mangasPage.mangas else (results + mangasPage.mangas).distinctBy { it.url }
                page = targetPage
                hasNextPage = mangasPage.hasNextPage
            }.onFailure { err ->
                errorMessage = err.message ?: err::class.java.simpleName
            }
            isLoading = false
        }
    }

    LaunchedEffect(sourceId) {
        loadPage(1, mode)
    }

    Row(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(source.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        if (source is HttpSource) "${source.lang} • ${source.baseUrl}" else source.lang,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (source is HttpSource) {
                    OutlinedButton(
                        enabled = !isOpeningWebView,
                        onClick = {
                            scope.launch {
                                isOpeningWebView = true
                                errorMessage = null
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        val ua = container.cfSolver.openInteractive(
                                            url = source.baseUrl,
                                            userAgent = container.network.defaultUserAgent,
                                        )
                                        if (!ua.isNullOrBlank()) {
                                            val host = java.net.URI.create(source.baseUrl).host
                                            if (!host.isNullOrBlank()) {
                                                eu.kanade.tachiyomi.network.interceptor.DesktopCloudflareSolverRegistry
                                                    .recordHostUserAgent(host, ua)
                                            }
                                        }
                                    }
                                }.onFailure { err ->
                                    errorMessage = "WebView failed: ${err.message ?: err::class.java.simpleName}"
                                }
                                isOpeningWebView = false
                            }
                        },
                    ) {
                        if (isOpeningWebView) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (isOpeningWebView) "Opening WebView..." else "Open WebView")
                    }
                }
                if (source is ConfigurableSource) {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Source settings")
                    }
                }
                if (filterList.isNotEmpty()) {
                    FilterChip(
                        selected = showFilters,
                        onClick = { showFilters = !showFilters },
                        leadingIcon = { Icon(Icons.Outlined.FilterList, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        label = { Text("Filters") },
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = mode == BrowseMode.POPULAR,
                    onClick = {
                        mode = BrowseMode.POPULAR
                        loadPage(1, BrowseMode.POPULAR)
                    },
                    label = { Text("Popular") },
                )
                if (source.supportsLatest) {
                    FilterChip(
                        selected = mode == BrowseMode.LATEST,
                        onClick = {
                            mode = BrowseMode.LATEST
                            loadPage(1, BrowseMode.LATEST)
                        },
                        label = { Text("Latest") },
                    )
                }
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search ${source.name}...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                            mode = BrowseMode.SEARCH
                            loadPage(1, BrowseMode.SEARCH)
                            true
                        } else {
                            false
                        }
                    },
                )
                Button(onClick = {
                    mode = BrowseMode.SEARCH
                    loadPage(1, BrowseMode.SEARCH)
                }) {
                    Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Search")
                }
            }

            if (errorMessage != null) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Error: $errorMessage",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { loadPage(1, mode) }) { Text("Retry") }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (isLoading && results.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (results.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No results found.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 155.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(results, key = { it.url }) { sManga ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        val mangaRow = container.repository.getOrCreateManga(
                                            sourceId = source.id,
                                            sManga = sManga,
                                            initialized = sManga.initialized,
                                        )
                                        onOpenManga(mangaRow._id)
                                    }
                                },
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                MangaCoverImage(
                                    url = sManga.thumbnail_url,
                                    sourceId = source.id,
                                    repoManager = container.repoManager,
                                    imageLoader = container.imageLoader,
                                    contentDescription = sManga.title,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(0.7f)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    sManga.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (hasNextPage) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        OutlinedButton(
                            enabled = !isLoading,
                            onClick = { loadPage(page + 1, mode) },
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text("Load More (Page ${page + 1})")
                        }
                    }
                }
            }
        }

        if (showFilters && filterList.isNotEmpty()) {
            Surface(
                tonalElevation = 2.dp,
                modifier = Modifier.width(310.dp).fillMaxHeight(),
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Filters", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Button(onClick = {
                            mode = BrowseMode.SEARCH
                            loadPage(1, BrowseMode.SEARCH)
                        }) { Text("Apply") }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    // Touch filterRevision so Compose refreshes cleanly on state mutations inside Filter objects.
                    val rev = filterRevision
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(filterList.list) { filter ->
                            FilterItemEditor(
                                filter = filter,
                                revision = rev,
                                onChanged = { filterRevision++ },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSettings && source is ConfigurableSource) {
        SourceSettingsDialog(
            container = container,
            source = source,
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun FilterItemEditor(
    filter: Filter<*>,
    @Suppress("UNUSED_PARAMETER") revision: Int,
    onChanged: () -> Unit,
) {
    when (filter) {
        is Filter.Header -> Text(
            filter.name,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 4.dp),
        )
        is Filter.Separator -> HorizontalDivider()
        is Filter.Text -> OutlinedTextField(
            value = filter.state,
            onValueChange = {
                filter.state = it
                onChanged()
            },
            label = { Text(filter.name) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        is Filter.CheckBox -> Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable {
                filter.state = !filter.state
                onChanged()
            },
        ) {
            Checkbox(
                checked = filter.state,
                onCheckedChange = {
                    filter.state = it
                    onChanged()
                },
            )
            Text(filter.name, style = MaterialTheme.typography.bodyMedium)
        }
        is Filter.TriState -> Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable {
                filter.state = (filter.state + 1) % 3
                onChanged()
            },
        ) {
            val toggleState = when (filter.state) {
                Filter.TriState.STATE_INCLUDE -> ToggleableState.On
                Filter.TriState.STATE_EXCLUDE -> ToggleableState.Indeterminate
                else -> ToggleableState.Off
            }
            TriStateCheckbox(
                state = toggleState,
                onClick = {
                    filter.state = (filter.state + 1) % 3
                    onChanged()
                },
            )
            val suffix = if (filter.isExcluded()) " (Excluded)" else ""
            Text(filter.name + suffix, style = MaterialTheme.typography.bodyMedium)
        }
        is Filter.Select<*> -> {
            var expanded by remember { mutableStateOf(false) }
            val currentText = filter.values.getOrNull(filter.state)?.toString().orEmpty()
            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { expanded = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("${filter.name}: $currentText", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    filter.values.forEachIndexed { idx, value ->
                        DropdownMenuItem(
                            text = { Text(value.toString()) },
                            onClick = {
                                filter.state = idx
                                expanded = false
                                onChanged()
                            },
                        )
                    }
                }
            }
        }
        is Filter.Sort -> Column(modifier = Modifier.fillMaxWidth()) {
            Text(filter.name, style = MaterialTheme.typography.labelLarge)
            filter.values.forEachIndexed { idx, label ->
                val selected = filter.state?.index == idx
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        val currentAsc = filter.state?.ascending ?: false
                        filter.state = if (selected) {
                            Filter.Sort.Selection(idx, !currentAsc)
                        } else {
                            Filter.Sort.Selection(idx, false)
                        }
                        onChanged()
                    }.padding(vertical = 4.dp),
                ) {
                    if (selected) {
                        Icon(
                            if (filter.state?.ascending == true) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Spacer(Modifier.width(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        is Filter.Group<*> -> {
            var expanded by remember { mutableStateOf(false) }
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(filter.name, style = MaterialTheme.typography.labelLarge)
                    Text(if (expanded) "Hide" else "Show (${filter.state.size})", style = MaterialTheme.typography.labelSmall)
                }
                if (expanded) {
                    Column(
                        modifier = Modifier.padding(start = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (child in filter.state) {
                            if (child is Filter<*>) {
                                FilterItemEditor(child, revision, onChanged)
                            }
                        }
                    }
                }
            }
        }
    }
}

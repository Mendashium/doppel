package yokai.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import yokai.desktop.DesktopAppContainer
import yokai.desktop.DesktopLibrarySort
import yokai.desktop.db.Category

private const val FILTER_ALL = -1L
private const val FILTER_UNCATEGORIZED = -2L

@Composable
fun LibraryScreen(
    container: DesktopAppContainer,
    onOpenManga: (Long) -> Unit,
    onGoSources: () -> Unit,
    onGoExtensions: () -> Unit,
) {
    val libraryMangas by container.repository.observeLibraryMangas().collectAsState(initial = emptyList())
    val stats by container.repository.observeLibraryStats().collectAsState(initial = emptyList())
    val categories by container.repository.observeCategories().collectAsState(initial = emptyList())
    val mangaCategories by container.repository.observeAllMangaCategories().collectAsState(initial = emptyList())
    val downloadedKeys by container.downloadManager.downloadedKeys.collectAsState()

    val librarySort by container.appPreferences.librarySort.changes()
        .collectAsState(container.appPreferences.librarySort.get())
    val sortAsc by container.appPreferences.librarySortAscending.changes()
        .collectAsState(container.appPreferences.librarySortAscending.get())
    val downloadedOnly by container.appPreferences.downloadedOnly.changes()
        .collectAsState(container.appPreferences.downloadedOnly.get())
    val showUnreadBadge by container.appPreferences.showUnreadBadge.changes()
        .collectAsState(container.appPreferences.showUnreadBadge.get())
    val showDownloadedBadge by container.appPreferences.showDownloadedBadge.changes()
        .collectAsState(container.appPreferences.showDownloadedBadge.get())
    val compactCards by container.appPreferences.compactLibraryCards.changes()
        .collectAsState(container.appPreferences.compactLibraryCards.get())

    val statsMap = remember(stats) { stats.associateBy { it.manga_id } }
    val downloadedCountByManga = remember(downloadedKeys) {
        downloadedKeys.groupingBy { it.sourceId to it.mangaUrl }.eachCount()
    }
    val mangaCategoryIdsMap = remember(mangaCategories) {
        mangaCategories.groupBy(keySelector = { it.manga_id }, valueTransform = { it.category_id })
            .mapValues { (_, ids) -> ids.toSet() }
    }

    val scope = rememberCoroutineScope()
    val searchFocusRequester = remember { FocusRequester() }
    var filterQuery by remember { mutableStateOf("") }
    var selectedCategoryFilter by remember { mutableStateOf(FILTER_ALL) }
    var showManageCategories by remember { mutableStateOf(false) }
    var isUpdatingLibrary by remember { mutableStateOf(false) }

    val filtered = remember(
        libraryMangas,
        filterQuery,
        selectedCategoryFilter,
        mangaCategoryIdsMap,
        categories,
        downloadedOnly,
        downloadedCountByManga,
        librarySort,
        sortAsc,
        statsMap,
    ) {
        val activeFilter = if (selectedCategoryFilter > 0L && categories.none { it._id == selectedCategoryFilter }) {
            FILTER_ALL
        } else {
            selectedCategoryFilter
        }
        val matching = libraryMangas.filter { manga ->
            val matchesQuery = filterQuery.isBlank() || manga.title.contains(filterQuery, ignoreCase = true)
            val assignedCats = mangaCategoryIdsMap[manga._id].orEmpty()
            val matchesCat = when (activeFilter) {
                FILTER_ALL -> true
                FILTER_UNCATEGORIZED -> assignedCats.isEmpty()
                else -> activeFilter in assignedCats
            }
            val dlCount = downloadedCountByManga[manga.source to manga.url] ?: 0
            val matchesDownloaded = !downloadedOnly || dlCount > 0
            matchesQuery && matchesCat && matchesDownloaded
        }
        val baseComparator = when (librarySort) {
            DesktopLibrarySort.TITLE -> compareBy<yokai.desktop.db.Manga> { it.title.lowercase() }
            DesktopLibrarySort.UNREAD_COUNT -> compareBy<yokai.desktop.db.Manga> {
                statsMap[it._id]?.unread_count ?: 0L
            }.thenBy { it.title.lowercase() }
            DesktopLibrarySort.DATE_ADDED -> compareBy<yokai.desktop.db.Manga> { it.date_added }
                .thenBy { it.title.lowercase() }
        }
        matching.sortedWith(if (sortAsc) baseComparator else baseComparator.reversed())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    ev.isCtrlPressed && ev.key == Key.F -> {
                        runCatching { searchFocusRequester.requestFocus() }
                        true
                    }
                    ev.key == Key.F5 && !isUpdatingLibrary -> {
                        isUpdatingLibrary = true
                        scope.launch {
                            runCatching { container.refreshLibraryFromSources() }
                            isUpdatingLibrary = false
                        }
                        true
                    }
                    else -> false
                }
            },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "${libraryMangas.size} saved series  •  Shortcuts: Ctrl+F filter, F5 refresh, Ctrl+1..5 tabs",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    enabled = !isUpdatingLibrary && libraryMangas.isNotEmpty(),
                    onClick = {
                        isUpdatingLibrary = true
                        scope.launch {
                            runCatching { container.refreshLibraryFromSources() }
                            isUpdatingLibrary = false
                        }
                    },
                ) {
                    if (isUpdatingLibrary) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.width(16.dp).height(16.dp))
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = null)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Update")
                }
                OutlinedButton(onClick = { showManageCategories = true }) {
                    Icon(Icons.Outlined.Category, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Categories")
                }
                OutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = { Text("Filter library (Ctrl+F)...") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.width(260.dp).focusRequester(searchFocusRequester),
                )
            }
        }

        if (categories.isNotEmpty() || downloadedCountByManga.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "downloaded_only") {
                    FilterChip(
                        selected = downloadedOnly,
                        onClick = { container.appPreferences.downloadedOnly.set(!downloadedOnly) },
                        label = { Text("Downloaded only") },
                    )
                }
                if (categories.isNotEmpty()) {
                    item(key = FILTER_ALL) {
                        FilterChip(
                            selected = selectedCategoryFilter == FILTER_ALL,
                            onClick = { selectedCategoryFilter = FILTER_ALL },
                            label = { Text("All (${libraryMangas.size})") },
                        )
                    }
                    items(categories, key = { it._id }) { category ->
                        val count = libraryMangas.count { category._id in mangaCategoryIdsMap[it._id].orEmpty() }
                        FilterChip(
                            selected = selectedCategoryFilter == category._id,
                            onClick = { selectedCategoryFilter = category._id },
                            label = { Text("${category.name} ($count)") },
                        )
                    }
                    item(key = FILTER_UNCATEGORIZED) {
                        val uncategorizedCount = libraryMangas.count { mangaCategoryIdsMap[it._id].isNullOrEmpty() }
                        if (uncategorizedCount > 0) {
                            FilterChip(
                                selected = selectedCategoryFilter == FILTER_UNCATEGORIZED,
                                onClick = { selectedCategoryFilter = FILTER_UNCATEGORIZED },
                                label = { Text("Uncategorized ($uncategorizedCount)") },
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (libraryMangas.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Your library is empty", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Add an extension repo, install a source, and add manga to library on Windows.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onGoExtensions) {
                            Icon(Icons.Outlined.Extension, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Extensions & Repos")
                        }
                        OutlinedButton(onClick = onGoSources) {
                            Icon(Icons.Outlined.Explore, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Browse Sources")
                        }
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = if (compactCards) 128.dp else 155.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(filtered, key = { it._id }) { manga ->
                    val mangaStats = statsMap[manga._id]
                    val unreadCount = mangaStats?.unread_count ?: 0L
                    val dlCount = downloadedCountByManga[manga.source to manga.url] ?: 0
                    val sourceName = container.repoManager.sourceById(manga.source)?.name ?: "Source #${manga.source}"
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenManga(manga._id) },
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Box {
                                MangaCoverImage(
                                    url = manga.thumbnail_url,
                                    sourceId = manga.source,
                                    repoManager = container.repoManager,
                                    imageLoader = container.imageLoader,
                                    contentDescription = manga.title,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(0.7f)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                                if (showDownloadedBadge && dlCount > 0) {
                                    Badge(
                                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                                    ) {
                                        Text("${dlCount} DL")
                                    }
                                }
                                if (showUnreadBadge && unreadCount > 0) {
                                    Badge(
                                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                                    ) {
                                        Text(unreadCount.toString())
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = manga.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = sourceName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showManageCategories) {
        ManageCategoriesDialog(
            container = container,
            categories = categories,
            onDismiss = { showManageCategories = false },
        )
    }
}

@Composable
private fun ManageCategoriesDialog(
    container: DesktopAppContainer,
    categories: List<Category>,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var newCategoryName by remember { mutableStateOf("") }
    var renamingCategory by remember { mutableStateOf<Category?>(null) }
    var renameText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Manage Categories") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newCategoryName,
                        onValueChange = { newCategoryName = it },
                        label = { Text("New category") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = newCategoryName.isNotBlank(),
                        onClick = {
                            val name = newCategoryName.trim()
                            newCategoryName = ""
                            scope.launch { container.createCategoryAndSync(name) }
                        },
                    ) {
                        Text("Add")
                    }
                }

                if (categories.isEmpty()) {
                    Text(
                        "No categories yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.height(220.dp).fillMaxWidth(),
                    ) {
                        items(categories, key = { it._id }) { category ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    category.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = {
                                    renamingCategory = category
                                    renameText = category.name
                                }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "Rename category")
                                }
                                IconButton(onClick = {
                                    scope.launch { container.deleteCategoryAndSync(category._id) }
                                }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Delete category")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )

    val editing = renamingCategory
    if (editing != null) {
        AlertDialog(
            onDismissRequest = { renamingCategory = null },
            title = { Text("Rename Category") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Category name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = renameText.isNotBlank(),
                    onClick = {
                        val trimmed = renameText.trim()
                        renamingCategory = null
                        scope.launch { container.renameCategoryAndSync(editing._id, trimmed) }
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingCategory = null }) { Text("Cancel") }
            },
        )
    }
}

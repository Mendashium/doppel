package yokai.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yokai.desktop.DesktopAppContainer
import yokai.desktop.db.Category
import yokai.desktop.db.Chapter
import yokai.desktop.db.Manga
import yokai.desktop.downloads.ChapterDownloadKey
import yokai.desktop.downloads.DownloadTaskStatus
import yokai.sync.ChapterPositionStore

@Composable
fun MangaDetailScreen(
    container: DesktopAppContainer,
    mangaId: Long,
    onBack: () -> Unit,
    onOpenChapter: (mangaId: Long, chapterId: Long, initialPage: Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var manga by remember(mangaId) { mutableStateOf<Manga?>(null) }
    val chapters by container.repository.observeChapters(mangaId).collectAsState(initial = emptyList())
    val allCategories by container.repository.observeCategories().collectAsState(initial = emptyList())
    val allMangaCategories by container.repository.observeAllMangaCategories().collectAsState(initial = emptyList())
    val downloadedKeys by container.downloadManager.downloadedKeys.collectAsState()
    val downloadQueue by container.downloadManager.queueState.collectAsState()
    val downloadQueueMap = remember(downloadQueue) { downloadQueue.associateBy { it.key } }
    val assignedCategoryIds = remember(allMangaCategories, mangaId) {
        allMangaCategories.filter { it.manga_id == mangaId }.map { it.category_id }.toSet()
    }
    var showCategoryDialog by remember(mangaId) { mutableStateOf(false) }
    var isRefreshing by remember(mangaId) { mutableStateOf(false) }
    var errorMessage by remember(mangaId) { mutableStateOf<String?>(null) }

    fun refreshFromSource(force: Boolean) {
        scope.launch {
            val current = container.repository.getMangaById(mangaId) ?: return@launch
            manga = current
            if (!force && current.initialized && chapters.isNotEmpty()) return@launch
            val source = container.repoManager.sourceById(current.source) ?: run {
                errorMessage = "Source #${current.source} is not loaded."
                return@launch
            }
            isRefreshing = true
            errorMessage = null
            runCatching {
                withContext(Dispatchers.IO) {
                    val sManga = SManga.create().apply {
                        url = current.url
                        title = current.title
                        thumbnail_url = current.thumbnail_url
                        initialized = current.initialized
                    }
                    source.getMangaUpdate(
                        manga = sManga,
                        chapters = emptyList(),
                        fetchDetails = true,
                        fetchChapters = true,
                    )
                }
            }.onSuccess { update ->
                val updatedManga = container.repository.getOrCreateManga(
                    sourceId = current.source,
                    sManga = update.manga.apply { url = current.url },
                    initialized = true,
                )
                container.repository.syncChapters(updatedManga, update.chapters)
                container.syncEngine.applyPendingForManga(updatedManga.source, updatedManga.url)
                manga = container.repository.getMangaById(mangaId)
            }.onFailure { err ->
                errorMessage = err.message ?: err::class.java.simpleName
            }
            isRefreshing = false
        }
    }

    LaunchedEffect(mangaId) {
        val loaded = container.repository.getMangaById(mangaId)
        manga = loaded
        if (loaded != null && (!loaded.initialized || container.repository.getChapters(mangaId).isEmpty())) {
            refreshFromSource(force = true)
        }
    }

    val currentManga = manga
    if (currentManga == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val resumeChapter: Chapter? = remember(chapters) {
        chapters.firstOrNull { !it.read && it.last_page_read > 0L }
            ?: chapters.lastOrNull { !it.read }
            ?: chapters.firstOrNull()
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
            }
            Text(
                currentManga.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            OutlinedButton(
                enabled = chapters.any { !it.read },
                onClick = {
                    scope.launch {
                        val unread = chapters.filter { !it.read }.reversed()
                        container.downloadManager.enqueueChapters(currentManga, unread)
                    }
                },
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Download Unread")
            }
            OutlinedButton(
                enabled = !isRefreshing,
                onClick = { refreshFromSource(force = true) },
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text("Refresh")
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            MangaCoverImage(
                url = currentManga.thumbnail_url,
                sourceId = currentManga.source,
                repoManager = container.repoManager,
                imageLoader = container.imageLoader,
                contentDescription = currentManga.title,
                modifier = Modifier
                    .width(150.dp)
                    .aspectRatio(0.7f)
                    .clip(RoundedCornerShape(10.dp)),
            )

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(currentManga.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                val meta = buildList {
                    currentManga.author?.takeIf { it.isNotBlank() }?.let { add("Author: $it") }
                    currentManga.artist?.takeIf { it.isNotBlank() && it != currentManga.author }?.let { add("Artist: $it") }
                    add("Status: ${statusLabel(currentManga.status.toInt())}")
                }.joinToString("  •  ")
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                currentManga.genres?.takeIf { it.isNotBlank() }?.let { genres ->
                    Text("Genres: $genres", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }

                currentManga.description?.takeIf { it.isNotBlank() }?.let { desc ->
                    Text(
                        desc,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            scope.launch {
                                val nextFav = !currentManga.favorite
                                manga = container.toggleMangaFavoriteAndSync(currentManga._id, nextFav)
                            }
                        },
                    ) {
                        Icon(
                            if (currentManga.favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (currentManga.favorite) "In Library" else "Add to Library")
                    }

                    if (currentManga.favorite) {
                        OutlinedButton(onClick = { showCategoryDialog = true }) {
                            Icon(Icons.Outlined.Category, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (assignedCategoryIds.isEmpty()) "Categories"
                                else "Categories (${assignedCategoryIds.size})",
                            )
                        }
                    }

                    if (resumeChapter != null) {
                        val resumeLabel = if (resumeChapter.last_page_read > 0) {
                            "Resume (${resumeChapter.name}, p.${resumeChapter.last_page_read + 1})"
                        } else {
                            "Start (${resumeChapter.name})"
                        }
                        OutlinedButton(
                            onClick = {
                                onOpenChapter(currentManga._id, resumeChapter._id, resumeChapter.last_page_read.toInt())
                            },
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(resumeLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        if (errorMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text("Error: $errorMessage", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))
        Text("${chapters.size} Chapter(s)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(chapters, key = { it._id }) { chapter ->
                val dlKey = ChapterDownloadKey(currentManga.source, currentManga.url, chapter.url)
                val isDownloaded = dlKey in downloadedKeys
                val dlTask = downloadQueueMap[dlKey]
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (chapter.read) 0.55f else 1f)
                        .clickable {
                            onOpenChapter(currentManga._id, chapter._id, chapter.last_page_read.toInt())
                        },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(chapter.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            val sub = buildList {
                                chapter.scanlator?.takeIf { it.isNotBlank() }?.let { add(it) }
                                if (!chapter.read && chapter.last_page_read > 0) {
                                    add("Page ${chapter.last_page_read + 1}")
                                } else if (chapter.read) {
                                    add("Read")
                                }
                                when {
                                    isDownloaded -> add("Downloaded")
                                    dlTask?.status == DownloadTaskStatus.QUEUED -> add("Queued")
                                    dlTask?.status == DownloadTaskStatus.DOWNLOADING -> add(
                                        if (dlTask.totalPages > 0) {
                                            "Downloading ${dlTask.downloadedPages}/${dlTask.totalPages}"
                                        } else {
                                            "Downloading..."
                                        },
                                    )
                                    dlTask?.status == DownloadTaskStatus.FAILED -> add("Download failed")
                                }
                            }.joinToString(" • ")
                            if (sub.isNotBlank()) {
                                Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Row {
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        when {
                                            isDownloaded -> container.downloadManager.deleteChapterDownload(
                                                currentManga.source,
                                                currentManga.url,
                                                chapter.url,
                                            )
                                            dlTask?.status == DownloadTaskStatus.QUEUED ||
                                                dlTask?.status == DownloadTaskStatus.DOWNLOADING ->
                                                container.downloadManager.cancelTask(dlKey)
                                            else -> container.downloadManager.enqueueChapter(currentManga, chapter)
                                        }
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = when {
                                        isDownloaded -> Icons.Outlined.DownloadDone
                                        dlTask?.status == DownloadTaskStatus.QUEUED ||
                                            dlTask?.status == DownloadTaskStatus.DOWNLOADING -> Icons.Outlined.Close
                                        else -> Icons.Outlined.Download
                                    },
                                    contentDescription = if (isDownloaded) "Delete Download" else "Download Chapter",
                                )
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    val newBookmark = !chapter.bookmark
                                    container.repository.toggleBookmark(chapter._id, newBookmark)
                                    val savedPos = container.positionStore.getPosition(
                                        currentManga.source,
                                        currentManga.url,
                                        chapter.url,
                                    )
                                    val resolved = ChapterPositionStore.resolveRestorePosition(
                                        chapter.last_page_read.toInt(),
                                        savedPos,
                                    )
                                    container.syncEngine.enqueueLocalChange(
                                        sourceId = currentManga.source,
                                        mangaUrl = currentManga.url,
                                        chapterUrl = chapter.url,
                                        read = chapter.read,
                                        bookmark = newBookmark,
                                        pageNumber = resolved.pageNumber,
                                        offsetFraction = resolved.offsetFraction,
                                    )
                                    container.triggerSyncAsync()
                                }
                            }) {
                                Icon(
                                    if (chapter.bookmark) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                    contentDescription = "Bookmark",
                                )
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    val newRead = !chapter.read
                                    val newLastPage = if (!newRead) 0 else chapter.last_page_read.toInt()
                                    val newFraction = if (!newRead) {
                                        0f
                                    } else {
                                        val savedPos = container.positionStore.getPosition(
                                            currentManga.source,
                                            currentManga.url,
                                            chapter.url,
                                        )
                                        ChapterPositionStore.resolveRestorePosition(newLastPage, savedPos).offsetFraction
                                    }
                                    container.repository.saveChapterProgress(
                                        chapterId = chapter._id,
                                        lastPageRead = newLastPage,
                                        read = newRead,
                                    )
                                    if (!newRead) {
                                        container.positionStore.savePosition(
                                            sourceId = currentManga.source,
                                            mangaUrl = currentManga.url,
                                            chapterUrl = chapter.url,
                                            pageNumber = 0,
                                            offsetFraction = 0f,
                                        )
                                    }
                                    container.syncEngine.enqueueLocalChange(
                                        sourceId = currentManga.source,
                                        mangaUrl = currentManga.url,
                                        chapterUrl = chapter.url,
                                        read = newRead,
                                        bookmark = chapter.bookmark,
                                        pageNumber = newLastPage,
                                        offsetFraction = newFraction,
                                    )
                                    if (newRead && container.appPreferences.removeAfterMarkedAsRead.get()) {
                                        container.downloadManager.deleteChapterDownload(
                                            currentManga.source,
                                            currentManga.url,
                                            chapter.url,
                                        )
                                    }
                                    container.triggerSyncAsync()
                                }
                            }) {
                                Icon(
                                    if (chapter.read) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                                    contentDescription = "Toggle read",
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCategoryDialog) {
        SetMangaCategoriesDialog(
            container = container,
            mangaId = currentManga._id,
            categories = allCategories,
            initialSelected = assignedCategoryIds,
            onDismiss = { showCategoryDialog = false },
        )
    }
}

@Composable
private fun SetMangaCategoriesDialog(
    container: DesktopAppContainer,
    mangaId: Long,
    categories: List<Category>,
    initialSelected: Set<Long>,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selected by remember(initialSelected) { mutableStateOf(initialSelected) }
    var quickNewName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Assign Categories") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = quickNewName,
                        onValueChange = { quickNewName = it },
                        label = { Text("New category") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = quickNewName.isNotBlank(),
                        onClick = {
                            val name = quickNewName.trim()
                            quickNewName = ""
                            scope.launch {
                                val created = container.createCategoryAndSync(name)
                                selected = selected + created._id
                            }
                        },
                    ) {
                        Text("Add")
                    }
                }

                if (categories.isEmpty()) {
                    Text(
                        "Create a category above to organize this manga.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(modifier = Modifier.height(200.dp).fillMaxWidth()) {
                        items(categories, key = { it._id }) { category ->
                            val isChecked = category._id in selected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selected = if (isChecked) selected - category._id else selected + category._id
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selected = if (checked) selected + category._id else selected - category._id
                                    },
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(category.name, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chosen = selected.toList()
                    onDismiss()
                    scope.launch { container.setMangaCategoriesAndSync(mangaId, chosen) }
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun statusLabel(status: Int): String = when (status) {
    SManga.ONGOING -> "Ongoing"
    SManga.COMPLETED -> "Completed"
    SManga.LICENSED -> "Licensed"
    SManga.PUBLISHING_FINISHED -> "Publishing Finished"
    SManga.CANCELLED -> "Cancelled"
    SManga.ON_HIATUS -> "On Hiatus"
    else -> "Unknown"
}

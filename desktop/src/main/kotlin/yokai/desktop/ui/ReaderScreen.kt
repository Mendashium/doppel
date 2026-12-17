package yokai.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import yokai.desktop.DesktopAppContainer
import yokai.desktop.db.Chapter
import yokai.desktop.db.Manga

private enum class FitMode { FIT_SCREEN, FIT_WIDTH }

@Composable
fun ReaderScreen(
    container: DesktopAppContainer,
    mangaId: Long,
    chapterId: Long,
    initialPage: Int,
    onBack: () -> Unit,
    onSwitchChapter: (Long, Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    var manga by remember(mangaId) { mutableStateOf<Manga?>(null) }
    var chapters by remember(mangaId) { mutableStateOf<List<Chapter>>(emptyList()) }
    var currentChapter by remember(chapterId) { mutableStateOf<Chapter?>(null) }
    var pages by remember(chapterId) { mutableStateOf<List<Page>>(emptyList()) }
    var currentPageIndex by remember(chapterId) { mutableIntStateOf(initialPage.coerceAtLeast(0)) }
    var isLoadingPages by remember(chapterId) { mutableStateOf(true) }
    var pageError by remember(chapterId) { mutableStateOf<String?>(null) }
    var fitMode by remember { mutableStateOf(FitMode.FIT_SCREEN) }

    val bitmaps = remember(chapterId) { mutableStateMapOf<Int, ImageBitmap>() }
    val pageErrors = remember(chapterId) { mutableStateMapOf<Int, String>() }
    val loadingIndices = remember(chapterId) { mutableStateMapOf<Int, Boolean>() }

    fun persistProgress(idx: Int, totalPages: Int) {
        if (totalPages <= 0) return
        val clamped = idx.coerceIn(0, totalPages - 1)
        val markRead = clamped >= totalPages - 1 || currentChapter?.read == true
        container.appScope.launch {
            container.repository.saveChapterProgress(chapterId, clamped, markRead)
        }
    }

    LaunchedEffect(chapterId) {
        isLoadingPages = true
        pageError = null
        val loadedManga = container.repository.getMangaById(mangaId)
        val loadedChapters = container.repository.getChapters(mangaId)
        val loadedChapter = container.repository.getChapter(chapterId)
        manga = loadedManga
        chapters = loadedChapters
        currentChapter = loadedChapter

        val source = loadedManga?.let { container.repoManager.sourceById(it.source) }
        if (loadedManga == null || loadedChapter == null || source == null) {
            pageError = "Source or chapter is unavailable."
            isLoadingPages = false
            return@LaunchedEffect
        }

        runCatching {
            withContext(Dispatchers.IO) {
                val sChapter = SChapter.create().apply {
                    url = loadedChapter.url
                    name = loadedChapter.name
                    scanlator = loadedChapter.scanlator
                    chapter_number = loadedChapter.chapter_number.toFloat()
                    date_upload = loadedChapter.date_upload
                }
                source.getPageList(sChapter)
            }
        }.onSuccess { list ->
            pages = list
            if (list.isNotEmpty()) {
                val startIdx = initialPage.coerceIn(0, list.lastIndex)
                currentPageIndex = startIdx
                persistProgress(startIdx, list.size)
            }
        }.onFailure { err ->
            pageError = err.message ?: err::class.java.simpleName
        }
        isLoadingPages = false
        runCatching { focusRequester.requestFocus() }
    }

    // Load current page + prefetch adjacent page, keeping a tight in-memory window.
    LaunchedEffect(chapterId, currentPageIndex, pages) {
        val currentSource = manga?.let { container.repoManager.sourceById(it.source) } ?: return@LaunchedEffect
        if (pages.isEmpty()) return@LaunchedEffect

        // Trim distant bitmaps from memory.
        val keysToDrop = bitmaps.keys.filter { kotlin.math.abs(it - currentPageIndex) > 3 }
        keysToDrop.forEach { bitmaps.remove(it) }

        val targets = listOf(currentPageIndex, currentPageIndex + 1, currentPageIndex - 1)
            .filter { it in pages.indices }

        for (idx in targets) {
            if (bitmaps.containsKey(idx) || loadingIndices[idx] == true) continue
            loadingIndices[idx] = true
            pageErrors.remove(idx)
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val page = pages[idx]
                        if (currentSource is HttpSource) {
                            if (page.imageUrl.isNullOrBlank()) {
                                page.imageUrl = currentSource.getImageUrl(page)
                            }
                            currentSource.getImage(page).use { resp ->
                                val bytes = resp.body.bytes()
                                SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
                            }
                        } else {
                            error("Unsupported non-HTTP source: ${currentSource::class.java.name}")
                        }
                    }
                }.onSuccess { bmp ->
                    bitmaps[idx] = bmp
                }.onFailure { err ->
                    pageErrors[idx] = err.message ?: "Image decode failed"
                }
                loadingIndices.remove(idx)
            }
        }
    }

    DisposableEffect(chapterId) {
        onDispose {
            if (pages.isNotEmpty()) {
                persistProgress(currentPageIndex, pages.size)
            }
        }
    }

    val chapterIdx = remember(chapters, chapterId) { chapters.indexOfFirst { it._id == chapterId } }
    // Chapters are stored newest-first (source_order 0 = newest).
    val nextChapter = if (chapterIdx > 0) chapters.getOrNull(chapterIdx - 1) else null
    val prevChapter = if (chapterIdx >= 0 && chapterIdx + 1 < chapters.size) chapters.getOrNull(chapterIdx + 1) else null

    fun goToPage(target: Int) {
        if (pages.isEmpty()) return
        val clamped = target.coerceIn(0, pages.lastIndex)
        currentPageIndex = clamped
        persistProgress(clamped, pages.size)
    }

    fun nextPageOrChapter() {
        if (pages.isEmpty()) return
        if (currentPageIndex < pages.lastIndex) {
            goToPage(currentPageIndex + 1)
        } else if (nextChapter != null) {
            persistProgress(currentPageIndex, pages.size)
            onSwitchChapter(nextChapter._id, 0)
        }
    }

    fun prevPageOrChapter() {
        if (pages.isEmpty()) return
        if (currentPageIndex > 0) {
            goToPage(currentPageIndex - 1)
        } else if (prevChapter != null) {
            onSwitchChapter(prevChapter._id, 0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionRight, Key.Spacebar -> {
                        nextPageOrChapter()
                        true
                    }
                    Key.DirectionLeft -> {
                        prevPageOrChapter()
                        true
                    }
                    Key.Escape -> {
                        onBack()
                        true
                    }
                    else -> false
                }
            },
    ) {
        // Top HUD
        Surface(color = Color(0xFF1E1E1E), contentColor = Color.White) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Column(modifier = Modifier.padding(start = 6.dp)) {
                        Text(
                            manga?.title.orEmpty(),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            currentChapter?.name.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFB0B0B0),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        fitMode = if (fitMode == FitMode.FIT_SCREEN) FitMode.FIT_WIDTH else FitMode.FIT_SCREEN
                    },
                ) {
                    Icon(Icons.Outlined.FitScreen, contentDescription = null, tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text(if (fitMode == FitMode.FIT_SCREEN) "Fit Screen" else "Fit Width", color = Color.White)
                }
            }
        }

        // Main page canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isLoadingPages -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color.White)
                    Text("Loading page list...", color = Color.White, modifier = Modifier.padding(top = 12.dp))
                }
                pageError != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Failed loading chapter: $pageError", color = MaterialTheme.colorScheme.error)
                    Button(onClick = onBack, modifier = Modifier.padding(top = 12.dp)) { Text("Back") }
                }
                pages.isEmpty() -> Text("No pages returned for this chapter.", color = Color.White)
                else -> {
                    val bmp = bitmaps[currentPageIndex]
                    val imgErr = pageErrors[currentPageIndex]
                    when {
                        bmp != null -> {
                            val scrollState = rememberScrollState()
                            val imgModifier = if (fitMode == FitMode.FIT_WIDTH) {
                                Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(scrollState)
                            } else {
                                Modifier.fillMaxSize()
                            }
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Image(
                                    bitmap = bmp,
                                    contentDescription = "Page ${currentPageIndex + 1}",
                                    contentScale = if (fitMode == FitMode.FIT_WIDTH) ContentScale.FillWidth else ContentScale.Fit,
                                    modifier = imgModifier,
                                )
                                // Invisible left / right click zones for fast single-page navigation
                                Row(modifier = Modifier.fillMaxSize()) {
                                    Box(
                                        modifier = Modifier
                                            .weight(0.35f)
                                            .fillMaxSize()
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                            ) { prevPageOrChapter() },
                                    )
                                    Box(modifier = Modifier.weight(0.30f).fillMaxSize())
                                    Box(
                                        modifier = Modifier
                                            .weight(0.35f)
                                            .fillMaxSize()
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                            ) { nextPageOrChapter() },
                                    )
                                }
                            }
                        }
                        imgErr != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Page ${currentPageIndex + 1} error: $imgErr", color = Color(0xFFFF8A80))
                            OutlinedButton(
                                onClick = {
                                    pageErrors.remove(currentPageIndex)
                                    bitmaps.remove(currentPageIndex)
                                },
                                modifier = Modifier.padding(top = 8.dp),
                            ) {
                                Text("Retry Page", color = Color.White)
                            }
                        }
                        else -> CircularProgressIndicator(color = Color.White)
                    }
                }
            }
        }

        // Bottom HUD
        Surface(color = Color(0xFF1E1E1E), contentColor = Color.White) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    enabled = prevChapter != null,
                    onClick = { prevChapter?.let { onSwitchChapter(it._id, 0) } },
                ) {
                    Icon(Icons.Outlined.SkipPrevious, contentDescription = "Previous Chapter", tint = if (prevChapter != null) Color.White else Color.Gray)
                }
                IconButton(
                    enabled = currentPageIndex > 0,
                    onClick = { prevPageOrChapter() },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.NavigateBefore, contentDescription = "Previous Page", tint = if (currentPageIndex > 0) Color.White else Color.Gray)
                }

                if (pages.size > 1) {
                    Slider(
                        value = currentPageIndex.toFloat(),
                        onValueChange = { goToPage(it.toInt()) },
                        valueRange = 0f..pages.lastIndex.toFloat(),
                        steps = (pages.size - 2).coerceAtLeast(0),
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }

                Text(
                    if (pages.isEmpty()) "0 / 0" else "${currentPageIndex + 1} / ${pages.size}",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )

                IconButton(
                    enabled = currentPageIndex < pages.lastIndex,
                    onClick = { nextPageOrChapter() },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.NavigateNext, contentDescription = "Next Page", tint = if (currentPageIndex < pages.lastIndex) Color.White else Color.Gray)
                }
                IconButton(
                    enabled = nextChapter != null,
                    onClick = { nextChapter?.let { onSwitchChapter(it._id, 0) } },
                ) {
                    Icon(Icons.Outlined.SkipNext, contentDescription = "Next Chapter", tint = if (nextChapter != null) Color.White else Color.Gray)
                }
            }
        }
    }
}

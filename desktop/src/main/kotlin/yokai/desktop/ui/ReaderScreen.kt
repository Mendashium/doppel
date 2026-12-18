package yokai.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewDay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import yokai.desktop.DesktopAppContainer
import yokai.desktop.DesktopReaderBackground
import yokai.desktop.DesktopReaderMode
import yokai.desktop.DesktopReaderPreferences
import yokai.desktop.db.Chapter
import yokai.desktop.db.Manga
import yokai.sync.ChapterPositionStore
import kotlin.math.roundToInt

private enum class FitMode { FIT_SCREEN, FIT_WIDTH }

private data class PendingRestore(
    val page: Int,
    val fraction: Float,
)

private class LatestReaderState(
    var manga: Manga? = null,
    var chapter: Chapter? = null,
    var pages: List<Page> = emptyList(),
    var pageIndex: Int = 0,
    var offsetFraction: Float = 0f,
    var isAtEnd: Boolean = false,
    var bookmark: Boolean = false,
)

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
    val readerPrefs = container.readerPreferences

    val readerMode by readerPrefs.readerMode.changes()
        .collectAsState(initial = readerPrefs.readerMode.get())
    val stripMaxWidthDp by readerPrefs.longStripMaxWidthDp.changes()
        .collectAsState(initial = readerPrefs.longStripMaxWidthDp.get())
    val readerBg by readerPrefs.readerBackground.changes()
        .collectAsState(initial = readerPrefs.readerBackground.get())

    var manga by remember(mangaId) { mutableStateOf<Manga?>(null) }
    var chapters by remember(mangaId) { mutableStateOf<List<Chapter>>(emptyList()) }
    var currentChapter by remember(chapterId) { mutableStateOf<Chapter?>(null) }
    var isBookmarked by remember(chapterId) { mutableStateOf(false) }
    var pages by remember(chapterId) { mutableStateOf<List<Page>>(emptyList()) }
    var localDownloadedFiles by remember(chapterId) { mutableStateOf<List<Path>>(emptyList()) }
    var currentPageIndex by remember(chapterId) { mutableIntStateOf(initialPage.coerceAtLeast(0)) }
    var activeOffsetFraction by remember(chapterId) { mutableFloatStateOf(0f) }
    var isLoadingPages by remember(chapterId) { mutableStateOf(true) }
    var pageError by remember(chapterId) { mutableStateOf<String?>(null) }
    var fitMode by remember { mutableStateOf(FitMode.FIT_SCREEN) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    var stripViewportSize by remember { mutableStateOf(IntSize.Zero) }
    var pendingRestore by remember(chapterId) { mutableStateOf<PendingRestore?>(null) }
    var isRestoringResize by remember(chapterId) { mutableStateOf(false) }
    var lastLayoutKey by remember(chapterId) { mutableStateOf<Pair<Int, Int>?>(null) }

    val bitmaps = remember(chapterId) { mutableStateMapOf<Int, ImageBitmap>() }
    val pageAspectRatios = remember(chapterId) { mutableStateMapOf<Int, Float>() }
    val pageErrors = remember(chapterId) { mutableStateMapOf<Int, String>() }
    val loadingIndices = remember(chapterId) { mutableStateMapOf<Int, Boolean>() }

    val latestState = remember(chapterId) { LatestReaderState() }

    fun persistProgressSnapshot(
        targetManga: Manga? = latestState.manga,
        targetChapter: Chapter? = latestState.chapter,
        targetPages: List<Page> = latestState.pages,
        idx: Int = latestState.pageIndex,
        fraction: Float = latestState.offsetFraction,
        reachedEnd: Boolean = latestState.isAtEnd,
    ) {
        if (targetPages.isEmpty() || targetManga == null || targetChapter == null) return
        val clamped = idx.coerceIn(0, targetPages.lastIndex)
        val clampedFraction = fraction.coerceIn(0f, 1f)
        val markRead = reachedEnd || clamped >= targetPages.lastIndex || targetChapter.read
        val editedAt = System.currentTimeMillis()
        container.appScope.launch {
            container.repository.saveChapterProgress(chapterId, clamped, markRead)
            container.positionStore.savePosition(
                sourceId = targetManga.source,
                mangaUrl = targetManga.url,
                chapterUrl = targetChapter.url,
                pageNumber = clamped,
                offsetFraction = clampedFraction,
                updatedAt = editedAt,
            )
            container.syncEngine.enqueueLocalChange(
                sourceId = targetManga.source,
                mangaUrl = targetManga.url,
                chapterUrl = targetChapter.url,
                read = markRead,
                bookmark = latestState.bookmark,
                pageNumber = clamped,
                offsetFraction = clampedFraction,
                editedAt = editedAt,
            )
        }
    }

    // Load chapter pages + resolve saved position (respecting stale-page mismatch rule).
    LaunchedEffect(chapterId) {
        isLoadingPages = true
        pageError = null
        val loadedManga = container.repository.getMangaById(mangaId)
        val loadedChapters = container.repository.getChapters(mangaId)
        val loadedChapter = container.repository.getChapter(chapterId)
        manga = loadedManga
        chapters = loadedChapters
        currentChapter = loadedChapter
        isBookmarked = loadedChapter?.bookmark == true
        latestState.manga = loadedManga
        latestState.chapter = loadedChapter
        latestState.bookmark = loadedChapter?.bookmark == true

        val localFiles = if (loadedManga != null && loadedChapter != null) {
            withContext(Dispatchers.IO) {
                container.downloadManager.getDownloadedPageFiles(
                    loadedManga.source,
                    loadedManga.url,
                    loadedChapter.url,
                )
            }
        } else {
            emptyList()
        }
        localDownloadedFiles = localFiles

        val source = loadedManga?.let { container.repoManager.sourceById(it.source) }
        if (loadedManga == null || loadedChapter == null || (localFiles.isEmpty() && source == null)) {
            pageError = "Source or chapter is unavailable."
            isLoadingPages = false
            return@LaunchedEffect
        }

        val syncPosition = container.positionStore.getPosition(
            sourceId = loadedManga.source,
            mangaUrl = loadedManga.url,
            chapterUrl = loadedChapter.url,
        )

        runCatching {
            if (localFiles.isNotEmpty()) {
                List(localFiles.size) { idx -> Page(idx) }
            } else {
                withContext(Dispatchers.IO) {
                    val sChapter = SChapter.create().apply {
                        url = loadedChapter.url
                        name = loadedChapter.name
                        scanlator = loadedChapter.scanlator
                        chapter_number = loadedChapter.chapter_number.toFloat()
                        date_upload = loadedChapter.date_upload
                    }
                    source!!.getPageList(sChapter)
                }
            }
        }.onSuccess { list ->
            pages = list
            latestState.pages = list
            if (list.isNotEmpty()) {
                val resolved = ChapterPositionStore.resolveRestorePosition(
                    savedLastPage = initialPage,
                    syncPosition = syncPosition,
                )
                val startIdx = resolved.pageNumber.coerceIn(0, list.lastIndex)
                val startFraction = if (resolved.pageNumber in list.indices) {
                    resolved.offsetFraction.coerceIn(0f, 1f)
                } else {
                    0f
                }
                currentPageIndex = startIdx
                activeOffsetFraction = startFraction
                latestState.pageIndex = startIdx
                latestState.offsetFraction = startFraction
                pendingRestore = PendingRestore(startIdx, startFraction)
            }
        }.onFailure { err ->
            pageError = err.message ?: err::class.java.simpleName
        }
        isLoadingPages = false
        runCatching { focusRequester.requestFocus() }
    }

    // Apply pending restore only after the target page's image height is known in Long Strip mode.
    LaunchedEffect(chapterId, readerMode, pendingRestore, pages) {
        val restore = pendingRestore ?: return@LaunchedEffect
        if (pages.isEmpty()) return@LaunchedEffect

        val targetPage = restore.page.coerceIn(0, pages.lastIndex)
        if (readerMode != DesktopReaderMode.LONG_STRIP) {
            currentPageIndex = targetPage
            activeOffsetFraction = 0f
            latestState.pageIndex = targetPage
            latestState.offsetFraction = 0f
            latestState.isAtEnd = targetPage >= pages.lastIndex
            pendingRestore = null
            persistProgressSnapshot(idx = targetPage, fraction = 0f, reachedEnd = targetPage >= pages.lastIndex)
            return@LaunchedEffect
        }

        if (listState.firstVisibleItemIndex != targetPage) {
            listState.scrollToItem(targetPage, 0)
        }

        snapshotFlow {
            bitmaps.containsKey(targetPage) ||
                pageAspectRatios.containsKey(targetPage) ||
                pageErrors.containsKey(targetPage)
        }.first { it }

        var measuredHeight = 0
        repeat(4) {
            withFrameNanos {}
            val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetPage }
            if (itemInfo != null && itemInfo.size > 0) {
                measuredHeight = itemInfo.size
            }
        }

        val offsetPx = if (pageErrors.containsKey(targetPage) || measuredHeight <= 0) {
            0
        } else {
            DesktopReaderMath.computeRestoreOffsetPx(restore.fraction, measuredHeight)
        }
        listState.scrollToItem(targetPage, offsetPx)
        withFrameNanos {}

        val restoredFraction = if (offsetPx > 0 && measuredHeight > 0) {
            DesktopReaderMath.computeOffsetFraction(offsetPx, measuredHeight)
        } else {
            restore.fraction
        }
        currentPageIndex = targetPage
        activeOffsetFraction = restoredFraction
        latestState.pageIndex = targetPage
        latestState.offsetFraction = restoredFraction
        pendingRestore = null
    }

    // Preserve exact relative spot in the strip across window resize or strip max-width changes.
    LaunchedEffect(chapterId, stripViewportSize.width, stripMaxWidthDp, readerMode) {
        if (readerMode != DesktopReaderMode.LONG_STRIP || pages.isEmpty() || stripViewportSize.width <= 0) {
            return@LaunchedEffect
        }
        val layoutKey = stripViewportSize.width to stripMaxWidthDp
        val previous = lastLayoutKey
        if (previous == null) {
            lastLayoutKey = layoutKey
            return@LaunchedEffect
        }
        if (previous == layoutKey || pendingRestore != null) {
            lastLayoutKey = layoutKey
            return@LaunchedEffect
        }

        val savedPage = latestState.pageIndex.coerceIn(0, pages.lastIndex)
        val savedFraction = latestState.offsetFraction.coerceIn(0f, 1f)
        isRestoringResize = true
        try {
            withFrameNanos {}
            withFrameNanos {}
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == savedPage }) {
                listState.scrollToItem(savedPage, 0)
                withFrameNanos {}
            }
            val newItemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == savedPage }
            val newHeight = newItemInfo?.size ?: 0
            val newOffset = DesktopReaderMath.computeRestoreOffsetPx(savedFraction, newHeight)
            listState.scrollToItem(savedPage, newOffset)
            withFrameNanos {}
            lastLayoutKey = layoutKey
        } finally {
            isRestoringResize = false
        }
    }

    val visibleRange by remember(pages) {
        derivedStateOf {
            val info = listState.layoutInfo.visibleItemsInfo
            if (info.isEmpty() || pages.isEmpty()) {
                IntRange.EMPTY
            } else {
                info.first().index.coerceIn(0, pages.lastIndex)..info.last().index.coerceIn(0, pages.lastIndex)
            }
        }
    }

    // Track scroll position, detect end of strip for read status, and persist once settled.
    LaunchedEffect(chapterId, readerMode, pages) {
        if (readerMode != DesktopReaderMode.LONG_STRIP || pages.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
            )
        }.collect { (firstIdx, firstOffsetPx, isScrolling) ->
            if (pendingRestore != null || isRestoringResize) return@collect
            val clampedIdx = firstIdx.coerceIn(0, pages.lastIndex)
            val infoList = listState.layoutInfo.visibleItemsInfo
            val topInfo = infoList.firstOrNull { it.index == clampedIdx }
            val fraction = topInfo?.let {
                DesktopReaderMath.computeOffsetFraction(firstOffsetPx, it.size)
            } ?: 0f

            val lastVisible = infoList.lastOrNull()
            val atEnd = DesktopReaderMath.isLongStripAtEnd(
                lastPageIndex = pages.lastIndex,
                lastVisibleIndex = lastVisible?.index,
                lastVisibleBottomPx = lastVisible?.let { it.offset + it.size },
                viewportBottomPx = listState.layoutInfo.viewportEndOffset,
                canScrollForward = listState.canScrollForward,
            )

            currentPageIndex = clampedIdx
            activeOffsetFraction = fraction
            latestState.pageIndex = clampedIdx
            latestState.offsetFraction = fraction
            if (atEnd) {
                latestState.isAtEnd = true
            }

            if (!isScrolling) {
                persistProgressSnapshot(idx = clampedIdx, fraction = fraction, reachedEnd = latestState.isAtEnd)
            }
        }
    }

    // Periodic safety save while dragging/scrolling continuously for several seconds.
    LaunchedEffect(chapterId, readerMode, pages) {
        if (readerMode != DesktopReaderMode.LONG_STRIP || pages.isEmpty()) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            while (scrolling && pendingRestore == null && !isRestoringResize) {
                delay(500)
                persistProgressSnapshot()
            }
        }
    }

    // Sliding-window lazy loader & memory eviction (preserving aspectRatios across evictions).
    LaunchedEffect(chapterId, readerMode, currentPageIndex, visibleRange, pendingRestore, pages, localDownloadedFiles) {
        val currentSource = manga?.let { container.repoManager.sourceById(it.source) }
        if (pages.isEmpty()) return@LaunchedEffect
        if (localDownloadedFiles.isEmpty() && currentSource == null) return@LaunchedEffect

        val activeWindow = when {
            pendingRestore != null -> DesktopReaderMath.computePrefetchWindow(
                visibleRange = pendingRestore!!.page..pendingRestore!!.page,
                totalPages = pages.size,
                beforeCount = 1,
                afterCount = 2,
            )
            readerMode == DesktopReaderMode.LONG_STRIP && !visibleRange.isEmpty() ->
                DesktopReaderMath.computePrefetchWindow(
                    visibleRange = visibleRange,
                    totalPages = pages.size,
                    beforeCount = 2,
                    afterCount = 3,
                )
            else -> DesktopReaderMath.computePrefetchWindow(
                visibleRange = currentPageIndex..currentPageIndex,
                totalPages = pages.size,
                beforeCount = 1,
                afterCount = 1,
            )
        }

        val keepAnchorRange = if (readerMode == DesktopReaderMode.LONG_STRIP && !visibleRange.isEmpty()) {
            visibleRange
        } else {
            currentPageIndex..currentPageIndex
        }
        val toEvict = DesktopReaderMath.selectEvictionIndices(
            loadedIndices = bitmaps.keys.toSet(),
            visibleRange = keepAnchorRange,
            keepMargin = 3,
            maxCached = 12,
        )
        toEvict.forEach { evictIdx ->
            if (evictIdx !in activeWindow) {
                bitmaps.remove(evictIdx)
            }
        }

        val prioritizedTargets = buildList {
            if (pendingRestore != null && pendingRestore!!.page in pages.indices) {
                add(pendingRestore!!.page)
            }
            addAll(activeWindow)
        }.distinct()

        for (idx in prioritizedTargets) {
            if (bitmaps.containsKey(idx) || loadingIndices[idx] == true) continue
            loadingIndices[idx] = true
            pageErrors.remove(idx)
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val offlineFile = localDownloadedFiles.getOrNull(idx)
                        if (offlineFile != null) {
                            val bytes = Files.readAllBytes(offlineFile)
                            SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
                        } else {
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
                                error("Unsupported non-HTTP source: ${currentSource?.javaClass?.name}")
                            }
                        }
                    }
                }.onSuccess { bmp ->
                    if (bmp.height > 0 && bmp.width > 0) {
                        pageAspectRatios[idx] = bmp.width.toFloat() / bmp.height.toFloat()
                    }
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
            if (pendingRestore == null && latestState.pages.isNotEmpty()) {
                persistProgressSnapshot()
                val m = latestState.manga
                val c = latestState.chapter
                val finishedChapter = latestState.isAtEnd || latestState.pageIndex >= latestState.pages.lastIndex
                if (m != null && c != null && finishedChapter && container.appPreferences.removeAfterRead.get()) {
                    container.appScope.launch {
                        container.downloadManager.deleteChapterDownload(m.source, m.url, c.url)
                    }
                }
            }
            container.triggerSyncAsync()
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
        activeOffsetFraction = 0f
        latestState.pageIndex = clamped
        latestState.offsetFraction = 0f
        if (clamped >= pages.lastIndex) {
            latestState.isAtEnd = true
        }
        persistProgressSnapshot(idx = clamped, fraction = 0f, reachedEnd = latestState.isAtEnd)
        if (readerMode == DesktopReaderMode.LONG_STRIP) {
            scope.launch { listState.scrollToItem(clamped, 0) }
        }
    }

    fun nextPageOrChapter() {
        if (pages.isEmpty()) return
        if (currentPageIndex < pages.lastIndex) {
            goToPage(currentPageIndex + 1)
        } else if (nextChapter != null) {
            persistProgressSnapshot(reachedEnd = true)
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

    fun scrollStripBy(deltaPx: Float) {
        scope.launch { listState.animateScrollBy(deltaPx) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(readerBg.colorHex))
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || showSettingsDialog) return@onPreviewKeyEvent false
                if (ev.key == Key.Escape) {
                    onBack()
                    return@onPreviewKeyEvent true
                }
                if (readerMode == DesktopReaderMode.LONG_STRIP) {
                    val viewportH = stripViewportSize.height.takeIf { it > 0 }?.toFloat() ?: 700f
                    when (ev.key) {
                        Key.DirectionDown -> {
                            scrollStripBy((viewportH * 0.25f).coerceAtLeast(160f))
                            true
                        }
                        Key.DirectionUp -> {
                            scrollStripBy(-(viewportH * 0.25f).coerceAtLeast(160f))
                            true
                        }
                        Key.PageDown, Key.Spacebar -> {
                            scrollStripBy((viewportH * 0.85f).coerceAtLeast(360f))
                            true
                        }
                        Key.PageUp -> {
                            scrollStripBy(-(viewportH * 0.85f).coerceAtLeast(360f))
                            true
                        }
                        Key.DirectionRight -> {
                            nextChapter?.let {
                                persistProgressSnapshot(reachedEnd = latestState.isAtEnd)
                                onSwitchChapter(it._id, 0)
                            }
                            true
                        }
                        Key.DirectionLeft -> {
                            prevChapter?.let { onSwitchChapter(it._id, 0) }
                            true
                        }
                        else -> false
                    }
                } else {
                    when (ev.key) {
                        Key.DirectionRight, Key.Spacebar, Key.DirectionDown -> {
                            nextPageOrChapter()
                            true
                        }
                        Key.DirectionLeft, Key.DirectionUp -> {
                            prevPageOrChapter()
                            true
                        }
                        else -> false
                    }
                }
            },
    ) {
        ReaderTopHud(
            mangaTitle = manga?.title.orEmpty(),
            chapterName = currentChapter?.name.orEmpty(),
            isBookmarked = isBookmarked,
            readerMode = readerMode,
            fitMode = fitMode,
            onBack = onBack,
            onToggleBookmark = {
                val targetBookmark = !isBookmarked
                isBookmarked = targetBookmark
                latestState.bookmark = targetBookmark
                val m = latestState.manga
                val c = latestState.chapter
                if (m != null && c != null) {
                    container.appScope.launch {
                        container.repository.toggleBookmark(c._id, targetBookmark)
                        container.syncEngine.enqueueLocalChange(
                            sourceId = m.source,
                            mangaUrl = m.url,
                            chapterUrl = c.url,
                            read = latestState.isAtEnd || c.read,
                            bookmark = targetBookmark,
                            pageNumber = latestState.pageIndex,
                            offsetFraction = latestState.offsetFraction,
                        )
                    }
                }
            },
            onToggleReaderMode = {
                val target = if (readerMode == DesktopReaderMode.LONG_STRIP) {
                    DesktopReaderMode.SINGLE_PAGE
                } else {
                    DesktopReaderMode.LONG_STRIP
                }
                readerPrefs.readerMode.set(target)
                if (target == DesktopReaderMode.LONG_STRIP && pages.isNotEmpty()) {
                    pendingRestore = PendingRestore(currentPageIndex, activeOffsetFraction)
                }
            },
            onToggleFitMode = {
                fitMode = if (fitMode == FitMode.FIT_SCREEN) FitMode.FIT_WIDTH else FitMode.FIT_SCREEN
            },
            onOpenSettings = { showSettingsDialog = true },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { stripViewportSize = it },
            contentAlignment = Alignment.Center,
        ) {
            when {
                isLoadingPages -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = if (readerBg.isLight) Color.Black else Color.White)
                    Text(
                        "Loading page list...",
                        color = if (readerBg.isLight) Color.Black else Color.White,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                pageError != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Failed loading chapter: $pageError", color = MaterialTheme.colorScheme.error)
                    Button(onClick = onBack, modifier = Modifier.padding(top = 12.dp)) { Text("Back") }
                }
                pages.isEmpty() -> Text(
                    "No pages returned for this chapter.",
                    color = if (readerBg.isLight) Color.Black else Color.White,
                )
                readerMode == DesktopReaderMode.LONG_STRIP -> LongStripReaderCanvas(
                    listState = listState,
                    pages = pages,
                    bitmaps = bitmaps,
                    aspectRatios = pageAspectRatios,
                    pageErrors = pageErrors,
                    maxWidthDp = if (stripMaxWidthDp == DesktopReaderPreferences.UNLIMITED_STRIP_WIDTH_DP) {
                        Dp.Unspecified
                    } else {
                        stripMaxWidthDp.dp
                    },
                    isLightBackground = readerBg.isLight,
                    onRetryPage = { idx ->
                        pageErrors.remove(idx)
                        bitmaps.remove(idx)
                    },
                )
                else -> SinglePageReaderCanvas(
                    currentPageIndex = currentPageIndex,
                    bitmap = bitmaps[currentPageIndex],
                    imageError = pageErrors[currentPageIndex],
                    fitMode = fitMode,
                    isLightBackground = readerBg.isLight,
                    onPrev = ::prevPageOrChapter,
                    onNext = ::nextPageOrChapter,
                    onRetry = {
                        pageErrors.remove(currentPageIndex)
                        bitmaps.remove(currentPageIndex)
                    },
                )
            }
        }

        ReaderBottomHud(
            pagesCount = pages.size,
            currentPageIndex = currentPageIndex,
            hasPrevChapter = prevChapter != null,
            hasNextChapter = nextChapter != null,
            onPrevChapter = { prevChapter?.let { onSwitchChapter(it._id, 0) } },
            onPrevPage = ::prevPageOrChapter,
            onSeekPage = ::goToPage,
            onNextPage = ::nextPageOrChapter,
            onNextChapter = {
                nextChapter?.let {
                    persistProgressSnapshot(reachedEnd = latestState.isAtEnd)
                    onSwitchChapter(it._id, 0)
                }
            },
        )
    }

    if (showSettingsDialog) {
        ReaderSettingsDialog(
            readerMode = readerMode,
            stripMaxWidthDp = stripMaxWidthDp,
            readerBg = readerBg,
            onSelectMode = { mode ->
                readerPrefs.readerMode.set(mode)
                if (mode == DesktopReaderMode.LONG_STRIP && pages.isNotEmpty()) {
                    pendingRestore = PendingRestore(currentPageIndex, activeOffsetFraction)
                }
            },
            onChangeStripMaxWidth = { readerPrefs.longStripMaxWidthDp.set(it) },
            onSelectBackground = { readerPrefs.readerBackground.set(it) },
            onDismiss = {
                showSettingsDialog = false
                runCatching { focusRequester.requestFocus() }
            },
        )
    }
}

@Composable
private fun ReaderTopHud(
    mangaTitle: String,
    chapterName: String,
    isBookmarked: Boolean,
    readerMode: DesktopReaderMode,
    fitMode: FitMode,
    onBack: () -> Unit,
    onToggleBookmark: () -> Unit,
    onToggleReaderMode: () -> Unit,
    onToggleFitMode: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Surface(color = Color(0xFF1E1E1E), contentColor = Color.White) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Column(modifier = Modifier.padding(start = 6.dp)) {
                    Text(
                        mangaTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        chapterName,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB0B0B0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            OutlinedButton(onClick = onToggleReaderMode) {
                Icon(
                    imageVector = if (readerMode == DesktopReaderMode.LONG_STRIP) {
                        Icons.Outlined.ViewDay
                    } else {
                        Icons.Outlined.AutoStories
                    },
                    contentDescription = null,
                    tint = Color.White,
                )
                Spacer(Modifier.width(6.dp))
                Text(readerMode.label, color = Color.White)
            }

            if (readerMode == DesktopReaderMode.SINGLE_PAGE) {
                OutlinedButton(onClick = onToggleFitMode) {
                    Icon(Icons.Outlined.FitScreen, contentDescription = null, tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text(if (fitMode == FitMode.FIT_SCREEN) "Fit Screen" else "Fit Width", color = Color.White)
                }
            }

            IconButton(onClick = onToggleBookmark) {
                Icon(
                    imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    contentDescription = "Bookmark Chapter",
                    tint = Color.White,
                )
            }

            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Outlined.Tune, contentDescription = "Reader Settings", tint = Color.White)
            }
        }
    }
}

@Composable
private fun LongStripReaderCanvas(
    listState: LazyListState,
    pages: List<Page>,
    bitmaps: Map<Int, ImageBitmap>,
    aspectRatios: Map<Int, Float>,
    pageErrors: Map<Int, String>,
    maxWidthDp: Dp,
    isLightBackground: Boolean,
    onRetryPage: (Int) -> Unit,
) {
    val contentTint = if (isLightBackground) Color.Black else Color.White

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                items = pages,
                key = { idx, _ -> idx },
            ) { idx, _ ->
                val widthModifier = if (maxWidthDp != Dp.Unspecified) {
                    Modifier.widthIn(max = maxWidthDp).fillMaxWidth()
                } else {
                    Modifier.fillMaxWidth()
                }
                val bmp = bitmaps[idx]
                val ratio = aspectRatios[idx]
                val err = pageErrors[idx]

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        bmp != null -> {
                            val imgRatio = if (bmp.height > 0 && bmp.width > 0) {
                                bmp.width.toFloat() / bmp.height.toFloat()
                            } else {
                                ratio ?: 0.7f
                            }
                            Image(
                                bitmap = bmp,
                                contentDescription = "Page ${idx + 1}",
                                contentScale = ContentScale.FillWidth,
                                modifier = widthModifier.aspectRatio(imgRatio),
                            )
                        }
                        err != null -> Column(
                            modifier = widthModifier.height(220.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("Page ${idx + 1} error: $err", color = Color(0xFFFF8A80))
                            OutlinedButton(
                                onClick = { onRetryPage(idx) },
                                modifier = Modifier.padding(top = 8.dp),
                            ) {
                                Text("Retry Page", color = contentTint)
                            }
                        }
                        ratio != null -> Box(
                            modifier = widthModifier.aspectRatio(ratio),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = contentTint)
                        }
                        else -> Box(
                            modifier = widthModifier.height(520.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = contentTint)
                        }
                    }
                }
            }
        }

        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(listState),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun SinglePageReaderCanvas(
    currentPageIndex: Int,
    bitmap: ImageBitmap?,
    imageError: String?,
    fitMode: FitMode,
    isLightBackground: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onRetry: () -> Unit,
) {
    val contentTint = if (isLightBackground) Color.Black else Color.White
    when {
        bitmap != null -> {
            val scrollState = rememberScrollState()
            val imgModifier = if (fitMode == FitMode.FIT_WIDTH) {
                Modifier.fillMaxWidth().verticalScroll(scrollState)
            } else {
                Modifier.fillMaxSize()
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "Page ${currentPageIndex + 1}",
                    contentScale = if (fitMode == FitMode.FIT_WIDTH) ContentScale.FillWidth else ContentScale.Fit,
                    modifier = imgModifier,
                )
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .weight(0.35f)
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onPrev() },
                    )
                    Box(modifier = Modifier.weight(0.30f).fillMaxSize())
                    Box(
                        modifier = Modifier
                            .weight(0.35f)
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onNext() },
                    )
                }
            }
        }
        imageError != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Page ${currentPageIndex + 1} error: $imageError", color = Color(0xFFFF8A80))
            OutlinedButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) {
                Text("Retry Page", color = contentTint)
            }
        }
        else -> CircularProgressIndicator(color = contentTint)
    }
}

@Composable
private fun ReaderBottomHud(
    pagesCount: Int,
    currentPageIndex: Int,
    hasPrevChapter: Boolean,
    hasNextChapter: Boolean,
    onPrevChapter: () -> Unit,
    onPrevPage: () -> Unit,
    onSeekPage: (Int) -> Unit,
    onNextPage: () -> Unit,
    onNextChapter: () -> Unit,
) {
    Surface(color = Color(0xFF1E1E1E), contentColor = Color.White) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(enabled = hasPrevChapter, onClick = onPrevChapter) {
                Icon(
                    Icons.Outlined.SkipPrevious,
                    contentDescription = "Previous Chapter",
                    tint = if (hasPrevChapter) Color.White else Color.Gray,
                )
            }
            IconButton(enabled = currentPageIndex > 0, onClick = onPrevPage) {
                Icon(
                    Icons.AutoMirrored.Outlined.NavigateBefore,
                    contentDescription = "Previous Page",
                    tint = if (currentPageIndex > 0) Color.White else Color.Gray,
                )
            }

            if (pagesCount > 1) {
                Slider(
                    value = currentPageIndex.toFloat(),
                    onValueChange = { onSeekPage(it.roundToInt()) },
                    valueRange = 0f..(pagesCount - 1).toFloat(),
                    steps = (pagesCount - 2).coerceAtLeast(0),
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }

            Text(
                if (pagesCount <= 0) "0 / 0" else "${currentPageIndex + 1} / $pagesCount",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            IconButton(enabled = currentPageIndex < pagesCount - 1, onClick = onNextPage) {
                Icon(
                    Icons.AutoMirrored.Outlined.NavigateNext,
                    contentDescription = "Next Page",
                    tint = if (currentPageIndex < pagesCount - 1) Color.White else Color.Gray,
                )
            }
            IconButton(enabled = hasNextChapter, onClick = onNextChapter) {
                Icon(
                    Icons.Outlined.SkipNext,
                    contentDescription = "Next Chapter",
                    tint = if (hasNextChapter) Color.White else Color.Gray,
                )
            }
        }
    }
}

@Composable
private fun ReaderSettingsDialog(
    readerMode: DesktopReaderMode,
    stripMaxWidthDp: Int,
    readerBg: DesktopReaderBackground,
    onSelectMode: (DesktopReaderMode) -> Unit,
    onChangeStripMaxWidth: (Int) -> Unit,
    onSelectBackground: (DesktopReaderBackground) -> Unit,
    onDismiss: () -> Unit,
) {
    val isFullWidth = stripMaxWidthDp == DesktopReaderPreferences.UNLIMITED_STRIP_WIDTH_DP

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reader Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Reading Mode", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DesktopReaderMode.entries.forEach { mode ->
                            FilterChip(
                                selected = readerMode == mode,
                                onClick = { onSelectMode(mode) },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Full Window Width (Long Strip)", style = MaterialTheme.typography.labelLarge)
                        Switch(
                            checked = isFullWidth,
                            onCheckedChange = { checked ->
                                onChangeStripMaxWidth(
                                    if (checked) {
                                        DesktopReaderPreferences.UNLIMITED_STRIP_WIDTH_DP
                                    } else {
                                        DesktopReaderPreferences.DEFAULT_STRIP_MAX_WIDTH_DP
                                    },
                                )
                            },
                        )
                    }

                    if (!isFullWidth) {
                        Text(
                            "Max Strip Width: ${stripMaxWidthDp} dp",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Slider(
                            value = stripMaxWidthDp.toFloat(),
                            onValueChange = { onChangeStripMaxWidth(it.roundToInt()) },
                            valueRange = DesktopReaderPreferences.MIN_STRIP_MAX_WIDTH_DP.toFloat()..
                                DesktopReaderPreferences.MAX_STRIP_MAX_WIDTH_DP.toFloat(),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Background Color", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DesktopReaderBackground.entries.forEach { bg ->
                            FilterChip(
                                selected = readerBg == bg,
                                onClick = { onSelectBackground(bg) },
                                label = { Text(bg.label) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
}

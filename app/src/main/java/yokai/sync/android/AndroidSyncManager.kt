package yokai.sync.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.chapter.models.ChapterUpdate
import yokai.domain.manga.interactor.GetManga
import yokai.sync.ChapterPositionStore
import yokai.sync.ChapterProgressSnapshot
import yokai.sync.OkHttpSyncTransport
import yokai.sync.RemoteChapterProgress
import yokai.sync.SavedChapterPosition
import yokai.sync.SyncConfig
import yokai.sync.SyncConfigStore
import yokai.sync.SyncDriverFactory
import yokai.sync.SyncEngine
import yokai.sync.SyncLocalChapterBridge
import yokai.sync.SyncStatusSnapshot

/**
 * Coordinates progress, read state, bookmarks, and long-strip in-page position sync
 * on Android while keeping upstream files minimal.
 */
object AndroidSyncManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var initialized = false

    lateinit var positionStore: ChapterPositionStore
        private set

    lateinit var configStore: SyncConfigStore
        private set

    lateinit var syncEngine: SyncEngine
        private set

    private lateinit var preferences: PreferencesHelper
    private lateinit var getManga: GetManga
    private lateinit var getChapter: GetChapter
    private lateinit var updateChapter: UpdateChapter

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            val networkHelper: NetworkHelper = Injekt.get()
            preferences = Injekt.get()
            getManga = Injekt.get()
            getChapter = Injekt.get()
            updateChapter = Injekt.get()

            positionStore = ChapterPositionStore(SyncDriverFactory(appCtx).createDriver())
            configStore = SyncConfigStore(appCtx)
            syncEngine = SyncEngine(
                positionStore = positionStore,
                configStore = configStore,
                transport = OkHttpSyncTransport(networkHelper.client),
                localBridge = AndroidLocalSyncBridge(),
            )
            initialized = true

            registerConnectivityCallback(appCtx)
            triggerSync()
        }
    }

    private fun registerConnectivityCallback(context: Context) {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (configStore.load().isConfigured && syncEngine.status.value.pendingOutboxCount > 0L) {
                            triggerSync()
                        }
                    }
                },
            )
        }.onFailure { err ->
            Logger.w(err) { "Unable to register sync connectivity callback" }
        }
    }

    fun statusSnapshot(): SyncStatusSnapshot {
        if (!initialized) return SyncStatusSnapshot()
        return syncEngine.status.value
    }

    fun loadConfig(): SyncConfig {
        if (!initialized) return SyncConfig()
        return configStore.load()
    }

    fun saveConfigAndSync(config: SyncConfig) {
        if (!initialized) return
        configStore.save(config)
        triggerSync()
    }

    fun triggerSync() {
        if (!initialized) return
        scope.launch {
            runCatching {
                syncEngine.refreshStatusSnapshot()
                syncEngine.syncNow()
            }.onFailure { err ->
                Logger.w(err) { "Android sync pass failed" }
            }
        }
    }

    suspend fun applyPendingForManga(manga: Manga?) {
        if (!initialized || manga == null) return
        runCatching {
            syncEngine.applyPendingForManga(manga.source, manga.url)
        }.onFailure { err ->
            Logger.w(err) { "Failed applying pending sync progress for ${manga.url}" }
        }
    }

    suspend fun resolveWebtoonPosition(
        manga: Manga?,
        chapter: Chapter?,
        savedLastPage: Int,
    ): SavedChapterPosition {
        val clamped = savedLastPage.coerceAtLeast(0)
        if (!initialized || manga == null || chapter == null) {
            return SavedChapterPosition(clamped, 0f)
        }
        val pos = runCatching {
            positionStore.getPosition(manga.source, manga.url, chapter.url)
        }.getOrNull()
        return ChapterPositionStore.resolveRestorePosition(clamped, pos)
    }

    /**
     * Records page-level progress from Android Paged/Webtoon viewers.
     * Passing explicit [offsetFraction] >= 0f updates `chapter_position` directly;
     * passing `null` preserves existing fraction only if the page number still matches.
     */
    fun recordChapterProgress(
        manga: Manga?,
        chapter: Chapter?,
        pageNumber: Int,
        offsetFraction: Float?,
        hasTrackers: Boolean = false,
        syncNowAfter: Boolean = false,
    ) {
        if (!initialized || manga == null || chapter == null) return
        if (preferences.incognitoMode().get() && !hasTrackers) return

        val clampedPage = pageNumber.coerceAtLeast(0)
        val now = System.currentTimeMillis()
        scope.launch {
            runCatching {
                val effectiveFraction = if (offsetFraction != null) {
                    val f = offsetFraction.coerceIn(0f, 1f)
                    positionStore.savePosition(
                        sourceId = manga.source,
                        mangaUrl = manga.url,
                        chapterUrl = chapter.url,
                        pageNumber = clampedPage,
                        offsetFraction = f,
                        updatedAt = now,
                    )
                    f
                } else {
                    val existing = positionStore.getPosition(manga.source, manga.url, chapter.url)
                    ChapterPositionStore.resolveRestorePosition(clampedPage, existing).offsetFraction
                }

                syncEngine.enqueueLocalChange(
                    sourceId = manga.source,
                    mangaUrl = manga.url,
                    chapterUrl = chapter.url,
                    read = chapter.read,
                    bookmark = chapter.bookmark,
                    pageNumber = clampedPage,
                    offsetFraction = effectiveFraction,
                    editedAt = now,
                )
                if (syncNowAfter) {
                    syncEngine.syncNow()
                }
            }.onFailure { err ->
                Logger.w(err) { "Failed recording Android sync chapter progress" }
            }
        }
    }

    /**
     * Persists a Webtoon scroll position change (top visible item + fraction) to local chapter DB,
     * `:sync`'s `chapter_position`, and `sync_outbox`.
     */
    fun recordWebtoonScrollPosition(
        manga: Manga?,
        chapter: Chapter?,
        pageNumber: Int,
        offsetFraction: Float,
        totalPages: Int,
        hasTrackers: Boolean,
        updateDbLastPage: Boolean,
    ) {
        if (!initialized || manga == null || chapter == null) return
        if (preferences.incognitoMode().get() && !hasTrackers) return

        val clampedPage = pageNumber.coerceAtLeast(0)
        val clampedFraction = offsetFraction.coerceIn(0f, 1f)
        val now = System.currentTimeMillis()

        if (updateDbLastPage && !chapter.read) {
            chapter.last_page_read = clampedPage
            if (totalPages > 0) {
                chapter.pages_left = (totalPages - clampedPage).coerceAtLeast(0)
            }
        }

        scope.launch {
            runCatching {
                val chapterId = chapter.id
                if (updateDbLastPage && chapterId != null && !chapter.read) {
                    updateChapter.await(
                        ChapterUpdate(
                            id = chapterId,
                            lastPageRead = clampedPage.toLong(),
                            pagesLeft = chapter.pages_left.toLong(),
                        ),
                    )
                }
                positionStore.savePosition(
                    sourceId = manga.source,
                    mangaUrl = manga.url,
                    chapterUrl = chapter.url,
                    pageNumber = clampedPage,
                    offsetFraction = clampedFraction,
                    updatedAt = now,
                )
                syncEngine.enqueueLocalChange(
                    sourceId = manga.source,
                    mangaUrl = manga.url,
                    chapterUrl = chapter.url,
                    read = chapter.read,
                    bookmark = chapter.bookmark,
                    pageNumber = if (chapter.read) chapter.last_page_read.coerceAtLeast(0) else clampedPage,
                    offsetFraction = clampedFraction,
                    editedAt = now,
                )
            }.onFailure { err ->
                Logger.w(err) { "Failed saving webtoon scroll position" }
            }
        }
    }

    fun recordChapterUpdates(
        manga: Manga?,
        chapters: List<Chapter>,
        resetPositionIfUnread: Boolean = false,
    ) {
        if (!initialized || manga == null || chapters.isEmpty()) return
        val now = System.currentTimeMillis()
        scope.launch {
            runCatching {
                for (ch in chapters) {
                    val savedPage = ch.last_page_read.coerceAtLeast(0)
                    val fraction = if (resetPositionIfUnread && !ch.read) {
                        positionStore.savePosition(manga.source, manga.url, ch.url, 0, 0f, now)
                        0f
                    } else {
                        val existing = positionStore.getPosition(manga.source, manga.url, ch.url)
                        ChapterPositionStore.resolveRestorePosition(savedPage, existing).offsetFraction
                    }
                    syncEngine.enqueueLocalChange(
                        sourceId = manga.source,
                        mangaUrl = manga.url,
                        chapterUrl = ch.url,
                        read = ch.read,
                        bookmark = ch.bookmark,
                        pageNumber = savedPage,
                        offsetFraction = fraction,
                        editedAt = now,
                    )
                }
                syncEngine.syncNow()
            }.onFailure { err ->
                Logger.w(err) { "Failed recording chapter batch updates for sync" }
            }
        }
    }

    private class AndroidLocalSyncBridge : SyncLocalChapterBridge {
        override suspend fun snapshotExistingProgress(): List<ChapterProgressSnapshot> {
            val allManga = getManga.awaitAll()
            val out = mutableListOf<ChapterProgressSnapshot>()
            for (manga in allManga) {
                val chapters = getChapter.awaitAll(manga, filterScanlators = false)
                for (ch in chapters) {
                    val page = ch.last_page_read.coerceAtLeast(0)
                    val savedPos = positionStore.getPosition(manga.source, manga.url, ch.url)
                    val effective = ChapterPositionStore.resolveRestorePosition(page, savedPos)
                    if (!ch.read && !ch.bookmark && effective.pageNumber <= 0 && effective.offsetFraction <= 0f) {
                        continue
                    }
                    out.add(
                        ChapterProgressSnapshot(
                            sourceId = manga.source,
                            mangaUrl = manga.url,
                            chapterUrl = ch.url,
                            read = ch.read,
                            bookmark = ch.bookmark,
                            pageNumber = effective.pageNumber,
                            offsetFraction = effective.offsetFraction,
                        ),
                    )
                }
            }
            return out
        }

        override suspend fun applyRemoteProgress(progress: RemoteChapterProgress): Boolean {
            val manga = getManga.awaitByUrlAndSource(progress.mangaUrl, progress.sourceId) ?: return false
            val mangaId = manga.id ?: return false
            val chapter = getChapter.awaitByUrlAndMangaId(
                chapterUrl = progress.chapterUrl,
                mangaId = mangaId,
                filterScanlators = false,
            ) ?: return false
            val chapterId = chapter.id ?: return false

            updateChapter.await(
                ChapterUpdate(
                    id = chapterId,
                    read = progress.read,
                    bookmark = progress.bookmark,
                    lastPageRead = progress.pageNumber.toLong().coerceAtLeast(0L),
                    pagesLeft = if (progress.read) 0L else chapter.pages_left.toLong(),
                ),
            )
            return true
        }
    }
}

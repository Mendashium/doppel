package yokai.sync.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import co.touchlab.kermit.Logger
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.models.Category
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.MangaImpl
import eu.kanade.tachiyomi.data.database.models.copyFrom
import eu.kanade.tachiyomi.data.database.models.prepareCoverUpdate
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.domain.manga.models.Manga
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.util.chapter.syncChaptersWithSource
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import yokai.domain.category.CategoryRepository
import yokai.domain.category.interactor.GetCategories
import yokai.domain.category.models.CategoryUpdate
import yokai.domain.chapter.interactor.GetChapter
import yokai.domain.chapter.interactor.UpdateChapter
import yokai.domain.chapter.models.ChapterUpdate
import yokai.domain.manga.MangaRepository
import yokai.domain.manga.interactor.GetManga
import yokai.domain.manga.interactor.UpdateManga
import yokai.domain.manga.models.MangaUpdate
import yokai.sync.CategoryIdGenerator
import yokai.sync.ChapterPositionStore
import yokai.sync.ChapterProgressSnapshot
import yokai.sync.LocalCategorySnapshot
import yokai.sync.LocalLibrarySnapshot
import yokai.sync.OkHttpSyncTransport
import yokai.sync.RemoteCategoryRecord
import yokai.sync.RemoteChapterProgress
import yokai.sync.RemoteLibraryEntry
import yokai.sync.SavedChapterPosition
import yokai.sync.SyncConfig
import yokai.sync.SyncConfigStore
import yokai.sync.SyncDriverFactory
import yokai.sync.SyncEngine
import yokai.sync.SyncLocalChapterBridge
import yokai.sync.SyncLocalLibraryBridge
import yokai.sync.SyncStatusSnapshot

private object RemoteSyncApplyContext :
    AbstractCoroutineContextElement(Key),
    CoroutineContext.Element {
    object Key : CoroutineContext.Key<RemoteSyncApplyContext>
}

/**
 * Coordinates progress, read state, bookmarks, long-strip in-page position,
 * and library/category sync on Android while keeping upstream files minimal.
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
    private lateinit var updateManga: UpdateManga
    private lateinit var mangaRepository: MangaRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var getCategories: GetCategories
    private lateinit var sourceManager: SourceManager
    private lateinit var coverCache: CoverCache
    private val hydrationMutex = Mutex()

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
            updateManga = Injekt.get()
            mangaRepository = Injekt.get()
            categoryRepository = Injekt.get()
            getCategories = Injekt.get()
            sourceManager = Injekt.get()
            coverCache = Injekt.get()

            positionStore = ChapterPositionStore(SyncDriverFactory(appCtx).createDriver())
            configStore = SyncConfigStore(appCtx)
            syncEngine = SyncEngine(
                positionStore = positionStore,
                configStore = configStore,
                transport = OkHttpSyncTransport(networkHelper.client),
                localBridge = AndroidLocalSyncBridge(),
                localLibraryBridge = AndroidLocalLibraryBridge(),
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

    suspend fun isApplyingRemoteSync(): Boolean =
        coroutineContext[RemoteSyncApplyContext.Key] != null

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

    suspend fun notifyMangaLibraryMutated(mangaIds: List<Long>) {
        if (!initialized || mangaIds.isEmpty() || isApplyingRemoteSync()) return
        val now = System.currentTimeMillis()
        scope.launch {
            runCatching {
                for (id in mangaIds.distinct()) {
                    val manga = mangaRepository.getMangaById(id) ?: continue
                    val categoryIds = if (manga.favorite) {
                        categoryRepository.getAllByMangaId(id).mapNotNull { it.id?.toLong() }
                    } else {
                        emptyList()
                    }
                    syncEngine.enqueueLocalLibraryChange(
                        sourceId = manga.source,
                        mangaUrl = manga.url,
                        inLibrary = manga.favorite,
                        dateAdded = manga.date_added,
                        title = manga.ogTitle.ifBlank { manga.title },
                        localCategoryIds = categoryIds,
                        editedAt = now,
                    )
                }
                syncEngine.syncNow()
            }.onFailure { err ->
                Logger.w(err) { "Failed recording library mutation for sync" }
            }
        }
    }

    suspend fun notifyCategoryCreatedOrUpdated(categoryId: Long) {
        if (!initialized || isApplyingRemoteSync()) return
        val now = System.currentTimeMillis()
        scope.launch {
            runCatching {
                val category = categoryRepository.getAll().firstOrNull { it.id?.toLong() == categoryId }
                    ?: return@runCatching
                syncEngine.enqueueLocalCategoryChange(
                    localId = categoryId,
                    name = category.name,
                    sortOrder = category.order,
                    flags = category.flags,
                    deleted = false,
                    editedAt = now,
                )
                syncEngine.syncNow()
            }.onFailure { err ->
                Logger.w(err) { "Failed recording category mutation for sync" }
            }
        }
    }

    suspend fun notifyCategoriesBulkMutated(categoryIds: List<Long>) {
        if (!initialized || categoryIds.isEmpty() || isApplyingRemoteSync()) return
        val now = System.currentTimeMillis()
        scope.launch {
            runCatching {
                val all = categoryRepository.getAll().associateBy { it.id?.toLong() }
                for (id in categoryIds.distinct()) {
                    val cat = all[id] ?: continue
                    syncEngine.enqueueLocalCategoryChange(
                        localId = id,
                        name = cat.name,
                        sortOrder = cat.order,
                        flags = cat.flags,
                        deleted = false,
                        editedAt = now,
                    )
                }
                syncEngine.syncNow()
            }.onFailure { err ->
                Logger.w(err) { "Failed recording bulk category updates for sync" }
            }
        }
    }

    suspend fun notifyCategoryDeleted(deletedCategory: Category) {
        if (!initialized || isApplyingRemoteSync()) return
        val id = deletedCategory.id?.toLong() ?: return
        val now = System.currentTimeMillis()
        scope.launch {
            runCatching {
                syncEngine.enqueueLocalCategoryChange(
                    localId = id,
                    name = deletedCategory.name,
                    sortOrder = deletedCategory.order,
                    flags = deletedCategory.flags,
                    deleted = true,
                    editedAt = now,
                )
                syncEngine.syncNow()
            }.onFailure { err ->
                Logger.w(err) { "Failed recording category deletion for sync" }
            }
        }
    }

    private class AndroidLocalSyncBridge : SyncLocalChapterBridge {
        override suspend fun snapshotExistingProgress(): List<ChapterProgressSnapshot> {
            val libraryManga = mangaRepository.getFavorites()
            val out = mutableListOf<ChapterProgressSnapshot>()
            for (manga in libraryManga) {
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

            withContext(RemoteSyncApplyContext) {
                updateChapter.await(
                    ChapterUpdate(
                        id = chapterId,
                        read = progress.read,
                        bookmark = progress.bookmark,
                        lastPageRead = progress.pageNumber.toLong().coerceAtLeast(0L),
                        pagesLeft = if (progress.read) 0L else chapter.pages_left.toLong(),
                    ),
                )
            }
            return true
        }
    }

    private class AndroidLocalLibraryBridge : SyncLocalLibraryBridge {
        override suspend fun snapshotExistingCategories(): List<LocalCategorySnapshot> {
            return getCategories.await().mapNotNull { cat ->
                val id = cat.id?.toLong() ?: return@mapNotNull null
                LocalCategorySnapshot(
                    localId = id,
                    name = cat.name,
                    sortOrder = cat.order,
                    flags = cat.flags,
                )
            }
        }

        override suspend fun snapshotExistingLibraryEntries(): List<LocalLibrarySnapshot> {
            return mangaRepository.getFavorites().mapNotNull { manga ->
                val mangaId = manga.id ?: return@mapNotNull null
                val catIds = categoryRepository.getAllByMangaId(mangaId).mapNotNull { it.id?.toLong() }
                LocalLibrarySnapshot(
                    sourceId = manga.source,
                    mangaUrl = manga.url,
                    inLibrary = true,
                    dateAdded = manga.date_added,
                    title = manga.ogTitle.ifBlank { manga.title },
                    localCategoryIds = catIds,
                )
            }
        }

        override suspend fun applyRemoteCategory(
            category: RemoteCategoryRecord,
            existingLocalId: Long?,
        ): Long? = withContext(RemoteSyncApplyContext) {
            val allCats = categoryRepository.getAll()
            if (category.deleted) {
                if (existingLocalId != null && allCats.any { it.id?.toLong() == existingLocalId }) {
                    categoryRepository.delete(existingLocalId)
                }
                return@withContext null
            }

            if (existingLocalId != null && allCats.any { it.id?.toLong() == existingLocalId }) {
                categoryRepository.update(
                    CategoryUpdate(
                        id = existingLocalId,
                        name = category.name,
                        order = category.sortOrder.toLong(),
                        flags = category.flags.toLong(),
                    ),
                )
                return@withContext existingLocalId
            }

            val legacyMatch = allCats.firstOrNull {
                CategoryIdGenerator.deriveLegacySyncId(it.name) == category.syncId
            }
            if (legacyMatch?.id != null) {
                val id = legacyMatch.id!!.toLong()
                categoryRepository.update(
                    CategoryUpdate(
                        id = id,
                        name = category.name,
                        order = category.sortOrder.toLong(),
                        flags = category.flags.toLong(),
                    ),
                )
                return@withContext id
            }

            val newCat = Category.create(category.name).apply {
                order = category.sortOrder
                flags = category.flags
            }
            categoryRepository.insert(newCat)
        }

        override suspend fun applyRemoteLibraryEntry(
            entry: RemoteLibraryEntry,
            mappedLocalCategoryIds: List<Long>,
        ) = withContext(RemoteSyncApplyContext) {
            val existing = mangaRepository.getMangaByUrlAndSource(entry.mangaUrl, entry.sourceId)
            val mangaId: Long? = if (existing?.id != null) {
                val id = existing.id!!
                mangaRepository.update(
                    MangaUpdate(
                        id = id,
                        favorite = entry.inLibrary,
                        dateAdded = entry.dateAdded.takeIf { it > 0L },
                        title = entry.title.takeIf { it.isNotBlank() && existing.ogTitle.isBlank() },
                        author = entry.author?.takeIf { existing.ogAuthor.isNullOrBlank() },
                        artist = entry.artist?.takeIf { existing.ogArtist.isNullOrBlank() },
                        description = entry.description?.takeIf { existing.ogDesc.isNullOrBlank() },
                        genres = entry.genres?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                            ?.takeIf { existing.ogGenre.isNullOrBlank() },
                        thumbnailUrl = entry.thumbnailUrl?.takeIf { existing.thumbnail_url.isNullOrBlank() },
                    ),
                )
                id
            } else if (entry.inLibrary) {
                val newManga = MangaImpl(source = entry.sourceId, url = entry.mangaUrl).apply {
                    ogTitle = entry.title.ifBlank { entry.mangaUrl }
                    ogAuthor = entry.author
                    ogArtist = entry.artist
                    ogDesc = entry.description
                    ogGenre = entry.genres
                    ogStatus = entry.status
                    thumbnail_url = entry.thumbnailUrl
                    favorite = true
                    date_added = entry.dateAdded
                    initialized = false
                }
                mangaRepository.insert(newManga)
            } else {
                null
            }

            if (mangaId != null) {
                mangaRepository.setCategories(
                    mangaId,
                    if (entry.inLibrary) mappedLocalCategoryIds.distinct() else emptyList(),
                )
            }
        }

        override suspend fun onRemoteLibrarySynced(entries: List<RemoteLibraryEntry>) {
            val targets = entries.filter { it.inLibrary }.map { it.sourceId to it.mangaUrl }.distinct()
            if (targets.isEmpty()) return
            scope.launch {
                hydrateTargetsFromSources(targets)
            }
        }
    }

    private suspend fun hydrateTargetsFromSources(targets: List<Pair<Long, String>>) = hydrationMutex.withLock {
        for ((sourceId, mangaUrl) in targets) {
            val manga = mangaRepository.getMangaByUrlAndSource(mangaUrl, sourceId) ?: continue
            if (!manga.favorite) continue
            val existingChapters = getChapter.awaitAll(manga, filterScanlators = false)
            if (manga.initialized && existingChapters.isNotEmpty()) {
                applyPendingForManga(manga)
                continue
            }
            val source = sourceManager.get(manga.source) as? CatalogueSource ?: continue
            try {
                val combined = runCatching {
                    source.getMangaUpdate(
                        manga = manga.copy(),
                        chapters = existingChapters,
                        fetchDetails = true,
                        fetchChapters = true,
                    )
                }
                val networkManga = combined.getOrNull()?.manga ?: runCatching {
                    source.getMangaUpdate(
                        manga = manga.copy(),
                        chapters = emptyList(),
                        fetchDetails = true,
                        fetchChapters = false,
                    ).manga
                }.getOrNull()
                if (networkManga != null) {
                    manga.prepareCoverUpdate(coverCache, networkManga, false)
                    if ((manga.ogTitle.isBlank() || manga.ogTitle == manga.url) && networkManga.title.isNotBlank()) {
                        manga.ogTitle = networkManga.title
                    }
                    manga.copyFrom(networkManga)
                    manga.initialized = true
                    updateManga.await(manga.toMangaUpdate())
                }

                val networkChapters = combined.getOrNull()?.chapters ?: runCatching {
                    source.getMangaUpdate(
                        manga = manga.copy(),
                        chapters = existingChapters,
                        fetchDetails = false,
                        fetchChapters = true,
                    ).chapters
                }.getOrDefault(emptyList())
                if (networkChapters.isNotEmpty()) {
                    syncChaptersWithSource(networkChapters, manga, source)
                }
                applyPendingForManga(manga)
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                Logger.w(err) { "Failed hydrating synced manga ${manga.url} from source ${manga.source}" }
            }
        }
    }
}

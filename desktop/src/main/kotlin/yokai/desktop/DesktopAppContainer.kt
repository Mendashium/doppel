package yokai.desktop

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import eu.kanade.tachiyomi.core.preference.DesktopPreferenceStore
import eu.kanade.tachiyomi.core.preference.PreferenceStore
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.network.interceptor.DesktopCloudflareSolverRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Path.Companion.toOkioPath
import org.koin.core.KoinApplication
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import xyz.nulldev.androidcompat.AndroidCompat
import xyz.nulldev.androidcompat.AndroidCompatInitializer
import xyz.nulldev.androidcompat.androidCompatModule
import xyz.nulldev.androidcompat.io.AndroidFiles
import yokai.desktop.data.DesktopLocalSyncBridge
import yokai.desktop.data.DesktopRepository
import yokai.desktop.db.Category
import yokai.desktop.db.Manga
import yokai.desktop.downloads.DesktopDownloadManager
import yokai.desktop.extensions.DesktopRepoManager
import yokai.sync.ChapterPositionStore
import yokai.sync.OkHttpSyncTransport
import yokai.sync.SyncConfig
import yokai.sync.SyncConfigStore
import yokai.sync.SyncDriverFactory
import yokai.sync.SyncEngine

class DesktopRuntimeApplication : Application()

sealed interface DesktopRoute {
    data object Library : DesktopRoute
    data object Sources : DesktopRoute
    data object Extensions : DesktopRoute
    data object Downloads : DesktopRoute
    data object Settings : DesktopRoute
    data class BrowseSource(val sourceId: Long, val initialQuery: String = "") : DesktopRoute
    data class MangaDetail(val mangaId: Long) : DesktopRoute
    data class Reader(val mangaId: Long, val chapterId: Long, val initialPage: Int = 0) : DesktopRoute
}

@OptIn(ExperimentalSerializationApi::class)
class DesktopAppContainer : AutoCloseable {
    val paths: DesktopPaths = DesktopPaths.resolve().apply { ensureCreated() }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val cefManager = DesktopCefManager(paths.jcefDir, paths.jcefCacheDir)
    val cfSolver = DesktopCloudflareSolverImpl(cefManager)

    private val koinApp: KoinApplication
    val context: Context
    val preferenceStore: PreferenceStore
    val appPreferences: DesktopAppPreferences
    val readerPreferences: DesktopReaderPreferences
    val network: NetworkHelper
    val repository: DesktopRepository
    val positionStore: ChapterPositionStore
    val syncConfigStore: SyncConfigStore
    val syncEngine: SyncEngine
    val loader: DesktopExtensionLoader
    val repoManager: DesktopRepoManager
    val downloadManager: DesktopDownloadManager
    val imageLoader: ImageLoader
    private val hydrationMutex = Mutex()

    init {
        cefManager.registerHooks()
        DesktopCloudflareSolverRegistry.solver = cfSolver

        AndroidCompatInitializer(paths.androidCompatRoot).init()
        val app = DesktopRuntimeApplication()
        koinApp = startKoin {
            modules(
                androidCompatModule(),
                module {
                    single<Application> { app }
                    single<PreferenceStore> {
                        DesktopPreferenceStore(
                            get<Context>().getSharedPreferences("yokai_desktop", Context.MODE_PRIVATE),
                        )
                    }
                    single { NetworkPreferences(get(), verboseLogging = false) }
                    single { NetworkHelper(get(), get()) }
                    single { JavaScriptEngine(get()) }
                    single {
                        Json {
                            ignoreUnknownKeys = true
                            explicitNulls = false
                        }
                    }
                    single<ProtoBuf> { ProtoBuf }
                },
            )
        }
        AndroidCompat().startApp(app)

        val koin = koinApp.koin
        context = koin.get()
        preferenceStore = koin.get()
        appPreferences = DesktopAppPreferences(preferenceStore)
        readerPreferences = DesktopReaderPreferences(preferenceStore)
        network = koin.get()
        val json: Json = koin.get()
        val protoBuf: ProtoBuf = koin.get()
        val androidFiles: AndroidFiles = koin.get()

        repository = DesktopRepository(paths.databaseFile)
        positionStore = ChapterPositionStore(SyncDriverFactory(paths.syncDatabaseFile).createDriver())
        syncConfigStore = SyncConfigStore()
        val syncBridge = DesktopLocalSyncBridge(
            repository = repository,
            positionStore = positionStore,
            onRemoteLibrarySyncedCallback = { entries ->
                hydrateSyncedLibraryEntriesAsync(entries.map { it.sourceId to it.mangaUrl })
            },
        )
        syncEngine = SyncEngine(
            positionStore = positionStore,
            configStore = syncConfigStore,
            transport = OkHttpSyncTransport(network.client),
            localBridge = syncBridge,
            localLibraryBridge = syncBridge,
        )
        loader = DesktopExtensionLoader(androidFiles, network)
        repoManager = DesktopRepoManager(network, protoBuf, json, loader, repository)
        downloadManager = DesktopDownloadManager(paths.downloadsDir, appPreferences, repoManager, appScope)

        imageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { network.client },
                    ),
                )
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(paths.imageCacheDir.toOkioPath())
                    .maxSizeBytes(512L * 1024 * 1024)
                    .build()
            }
            .build()

        appScope.launch {
            repoManager.initializeFromDisk()
            if (repository.getRepos().isNotEmpty()) {
                runCatching { repoManager.refreshAllRepos() }
            }
            if (appPreferences.updateLibraryOnStartup.get()) {
                runCatching { refreshLibraryFromSources() }
            } else {
                runCatching { hydrateUninitializedLibraryEntries() }
            }
        }
        appScope.launch {
            syncEngine.refreshStatusSnapshot()
            syncEngine.syncNow()
            while (isActive) {
                delay(30_000)
                if (syncConfigStore.load().isConfigured && syncEngine.status.value.pendingOutboxCount > 0L) {
                    syncEngine.syncNow()
                }
            }
        }
    }

    fun triggerSyncAsync() {
        appScope.launch {
            syncEngine.syncNow()
        }
    }

    fun updateSyncConfig(config: SyncConfig) {
        syncConfigStore.save(config)
        triggerSyncAsync()
    }

    suspend fun clearImageCache() {
        runCatching { imageLoader.memoryCache?.clear() }
        runCatching { imageLoader.diskCache?.clear() }
    }

    fun clearCookies() {
        runCatching { network.cookieJar.removeAll() }
    }

    suspend fun refreshLibraryFromSources(): Int {
        val favorites = repository.snapshotLibraryEntriesForSync()
        var updatedCount = 0
        for (fav in favorites) {
            val source = repoManager.sourceById(fav.sourceId) ?: continue
            runCatching {
                val sManga = eu.kanade.tachiyomi.source.model.SManga.create().apply {
                    url = fav.mangaUrl
                    title = fav.title
                    thumbnail_url = fav.thumbnailUrl
                    initialized = true
                }
                val update = source.getMangaUpdate(
                    manga = sManga,
                    chapters = emptyList(),
                    fetchDetails = true,
                    fetchChapters = true,
                )
                val updatedManga = repository.getOrCreateManga(fav.sourceId, update.manga.apply { url = fav.mangaUrl }, true)
                repository.syncChapters(updatedManga, update.chapters)
                syncEngine.applyPendingForManga(updatedManga.source, updatedManga.url)
                updatedCount++
            }
        }
        return updatedCount
    }

    fun hydrateSyncedLibraryEntriesAsync(targets: List<Pair<Long, String>>) {
        if (targets.isEmpty()) return
        appScope.launch {
            hydrateTargetsFromSources(targets.distinct())
        }
    }

    private suspend fun hydrateUninitializedLibraryEntries() {
        val uninitializedTargets = repository.getFavoriteMangas()
            .filter { !it.initialized }
            .map { it.source to it.url }
        if (uninitializedTargets.isNotEmpty()) {
            hydrateTargetsFromSources(uninitializedTargets)
        }
    }

    private suspend fun hydrateTargetsFromSources(targets: List<Pair<Long, String>>) = hydrationMutex.withLock {
        for ((sourceId, mangaUrl) in targets) {
            val existing = repository.getMangaBySourceAndUrl(sourceId, mangaUrl) ?: continue
            if (existing.initialized && repository.getChapters(existing._id).isNotEmpty()) {
                syncEngine.applyPendingForManga(sourceId, mangaUrl)
                continue
            }
            val source = repoManager.sourceById(sourceId) ?: continue
            runCatching {
                val sManga = eu.kanade.tachiyomi.source.model.SManga.create().apply {
                    url = existing.url
                    title = existing.title
                    thumbnail_url = existing.thumbnail_url
                    initialized = existing.initialized
                }
                val update = source.getMangaUpdate(
                    manga = sManga,
                    chapters = emptyList(),
                    fetchDetails = true,
                    fetchChapters = true,
                )
                val updatedManga = repository.getOrCreateManga(
                    sourceId,
                    update.manga.apply { url = mangaUrl },
                    initialized = true,
                )
                repository.syncChapters(updatedManga, update.chapters)
                syncEngine.applyPendingForManga(updatedManga.source, updatedManga.url)
            }
        }
    }

    private suspend fun enqueueLibrarySnapshotForManga(manga: Manga, categoryIds: List<Long>) {
        syncEngine.enqueueLocalLibraryChange(
            sourceId = manga.source,
            mangaUrl = manga.url,
            inLibrary = manga.favorite,
            dateAdded = manga.date_added,
            title = manga.title,
            localCategoryIds = categoryIds,
        )
    }

    suspend fun toggleMangaFavoriteAndSync(mangaId: Long, favorite: Boolean): Manga? {
        val updated = repository.setFavorite(mangaId, favorite) ?: return null
        if (!favorite) {
            repository.setMangaCategories(mangaId, emptyList())
        }
        val catIds = if (favorite) repository.getCategoryIdsForManga(mangaId) else emptyList()
        enqueueLibrarySnapshotForManga(updated, catIds)
        triggerSyncAsync()
        return updated
    }

    suspend fun setMangaCategoriesAndSync(mangaId: Long, categoryIds: List<Long>) {
        repository.setMangaCategories(mangaId, categoryIds)
        val manga = repository.getMangaById(mangaId) ?: return
        if (!manga.favorite) return
        enqueueLibrarySnapshotForManga(manga, categoryIds)
        triggerSyncAsync()
    }

    suspend fun createCategoryAndSync(name: String): Category {
        val created = repository.createCategory(name)
        syncEngine.enqueueLocalCategoryChange(
            localId = created._id,
            name = created.name,
            sortOrder = created.sort_order.toInt(),
            flags = created.flags.toInt(),
            deleted = false,
        )
        triggerSyncAsync()
        return created
    }

    suspend fun renameCategoryAndSync(categoryId: Long, newName: String) {
        val existing = repository.getCategoryById(categoryId) ?: return
        val updated = repository.updateCategory(
            id = categoryId,
            name = newName,
            sortOrder = existing.sort_order,
            flags = existing.flags,
        ) ?: return
        syncEngine.enqueueLocalCategoryChange(
            localId = updated._id,
            name = updated.name,
            sortOrder = updated.sort_order.toInt(),
            flags = updated.flags.toInt(),
            deleted = false,
        )
        triggerSyncAsync()
    }

    suspend fun deleteCategoryAndSync(categoryId: Long) {
        val existing = repository.getCategoryById(categoryId) ?: return
        val affectedMangaIds = repository.snapshotLibraryEntriesForSync()
            .filter { categoryId in it.localCategoryIds }
        repository.deleteCategory(categoryId)
        syncEngine.enqueueLocalCategoryChange(
            localId = existing._id,
            name = existing.name,
            sortOrder = existing.sort_order.toInt(),
            flags = existing.flags.toInt(),
            deleted = true,
        )
        // Re-enqueue affected manga so server category lists stay consistent after deletion.
        affectedMangaIds.forEach { entry ->
            syncEngine.enqueueLocalLibraryChange(
                sourceId = entry.sourceId,
                mangaUrl = entry.mangaUrl,
                inLibrary = entry.inLibrary,
                dateAdded = entry.dateAdded,
                title = entry.title,
                localCategoryIds = entry.localCategoryIds.filterNot { it == categoryId },
            )
        }
        triggerSyncAsync()
    }

    override fun close() {
        DesktopCloudflareSolverRegistry.solver = null
        appScope.cancel()
        runCatching {
            repoManager.loadedExtensions.value.values.forEach { it.close() }
        }
        runCatching { repository.close() }
        runCatching { positionStore.close() }
        runCatching { cefManager.shutdown() }
        runCatching {
            network.client.dispatcher.executorService.shutdown()
            network.client.connectionPool.evictAll()
            network.client.cache?.close()
        }
        stopKoin()
    }
}

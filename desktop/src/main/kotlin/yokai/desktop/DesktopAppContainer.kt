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
    val readerPreferences: DesktopReaderPreferences
    val network: NetworkHelper
    val repository: DesktopRepository
    val positionStore: ChapterPositionStore
    val syncConfigStore: SyncConfigStore
    val syncEngine: SyncEngine
    val loader: DesktopExtensionLoader
    val repoManager: DesktopRepoManager
    val imageLoader: ImageLoader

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
        readerPreferences = DesktopReaderPreferences(preferenceStore)
        network = koin.get()
        val json: Json = koin.get()
        val protoBuf: ProtoBuf = koin.get()
        val androidFiles: AndroidFiles = koin.get()

        repository = DesktopRepository(paths.databaseFile)
        positionStore = ChapterPositionStore(SyncDriverFactory(paths.syncDatabaseFile).createDriver())
        syncConfigStore = SyncConfigStore()
        syncEngine = SyncEngine(
            positionStore = positionStore,
            configStore = syncConfigStore,
            transport = OkHttpSyncTransport(network.client),
            localBridge = DesktopLocalSyncBridge(repository, positionStore),
        )
        loader = DesktopExtensionLoader(androidFiles, network)
        repoManager = DesktopRepoManager(network, protoBuf, json, loader, repository)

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

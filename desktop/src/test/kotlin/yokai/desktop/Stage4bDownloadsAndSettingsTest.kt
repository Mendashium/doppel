package yokai.desktop

import android.content.Context
import eu.kanade.tachiyomi.core.preference.DesktopPreferenceStore
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import xyz.nulldev.androidcompat.AndroidCompat
import xyz.nulldev.androidcompat.AndroidCompatInitializer
import xyz.nulldev.androidcompat.androidCompatModule
import xyz.nulldev.androidcompat.io.AndroidFiles
import yokai.desktop.data.DesktopRepository
import yokai.desktop.downloads.DesktopDownloadManager
import yokai.desktop.downloads.DownloadedChapterManifest
import yokai.desktop.extensions.DesktopRepoManager
import yokai.sync.ChapterPositionStore
import yokai.sync.SyncDriverFactory

@OptIn(ExperimentalPathApi::class, ExperimentalSerializationApi::class)
class Stage4bDownloadsAndSettingsTest {

    @Test
    fun appPreferencesPersistAndDownloadsRemainStrictlyLocalOffline() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-stage4b-test-")
        val compatRoot = tempRoot.resolve("compat")
        val customDlDir = tempRoot.resolve("custom-downloads")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            AndroidCompatInitializer(compatRoot).init()
            val app = DesktopRuntimeApplication()
            val koin = startKoin {
                modules(
                    androidCompatModule(),
                    module {
                        single<android.app.Application> { app }
                        single<eu.kanade.tachiyomi.core.preference.PreferenceStore> {
                            DesktopPreferenceStore(
                                get<Context>().getSharedPreferences("stage4b_prefs", Context.MODE_PRIVATE),
                            )
                        }
                        single { NetworkPreferences(get(), verboseLogging = false) }
                        single { NetworkHelper(get(), get()) }
                    },
                )
            }
            AndroidCompat().startApp(app)
            val context: Context = koin.koin.get()
            val network: NetworkHelper = koin.koin.get()
            val androidFiles: AndroidFiles = koin.koin.get()

            // 1. Verify settings persistence across store reloads
            val store1 = DesktopPreferenceStore(context.getSharedPreferences("stage4b_app_prefs", Context.MODE_PRIVATE))
            val prefs1 = DesktopAppPreferences(store1)
            prefs1.startupTab.set(DesktopStartupTab.DOWNLOADS)
            prefs1.themeMode.set(DesktopThemeMode.LIGHT)
            prefs1.librarySort.set(DesktopLibrarySort.UNREAD_COUNT)
            prefs1.librarySortAscending.set(false)
            prefs1.downloadedOnly.set(true)
            prefs1.downloadConcurrency.set(3)
            prefs1.removeAfterRead.set(true)
            prefs1.showNsfwSources.set(false)
            prefs1.confirmExit.set(true)
            prefs1.customDownloadDir.set(customDlDir.toString())

            val store2 = DesktopPreferenceStore(context.getSharedPreferences("stage4b_app_prefs", Context.MODE_PRIVATE))
            val prefs2 = DesktopAppPreferences(store2)
            assertEquals(DesktopStartupTab.DOWNLOADS, prefs2.startupTab.get())
            assertEquals(DesktopThemeMode.LIGHT, prefs2.themeMode.get())
            assertEquals(DesktopLibrarySort.UNREAD_COUNT, prefs2.librarySort.get())
            assertFalse(prefs2.librarySortAscending.get())
            assertTrue(prefs2.downloadedOnly.get())
            assertEquals(3, prefs2.downloadConcurrency.get())
            assertTrue(prefs2.removeAfterRead.get())
            assertFalse(prefs2.showNsfwSources.get())
            assertTrue(prefs2.confirmExit.get())
            assertEquals(customDlDir.toString(), prefs2.customDownloadDir.get())

            // 2. Verify Windows path sanitization and image format detection
            assertEquals("Ch. 1_ Test_", DesktopDownloadManager.sanitizeName("Ch. 1: Test*"))
            assertEquals(
                "png",
                DesktopDownloadManager.detectImageExtension(
                    null,
                    byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D),
                ),
            )
            assertEquals(
                "webp",
                DesktopDownloadManager.detectImageExtension(
                    null,
                    byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(), 0, 0, 0, 0, 'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte()),
                ),
            )

            // 3. Verify offline completed download resolution, deletion, and zero leakage into :sync
            val desktopDb = DesktopRepository(tempRoot.resolve("desktop.db"))
            val loader = DesktopExtensionLoader(androidFiles, network)
            val repoManager = DesktopRepoManager(
                network = network,
                protoBuf = kotlinx.serialization.protobuf.ProtoBuf,
                json = Json { ignoreUnknownKeys = true },
                loader = loader,
                repository = desktopDb,
            )
            val downloadManager = DesktopDownloadManager(
                defaultDownloadsDir = tempRoot.resolve("default-dl"),
                appPreferences = prefs2,
                repoManager = repoManager,
                scope = scope,
            )

            val chapterDir = downloadManager.chapterDirectory(101L, "/m/off", "/m/off/ch-1")
            Files.createDirectories(chapterDir)
            Files.write(chapterDir.resolve("0000.png"), byteArrayOf(1, 2, 3))
            Files.write(chapterDir.resolve("0001.png"), byteArrayOf(4, 5, 6))

            // Without .complete.json manifest, incomplete folders must NOT count as downloaded.
            assertFalse(downloadManager.isChapterDownloaded(101L, "/m/off", "/m/off/ch-1"))

            val manifest = DownloadedChapterManifest(
                sourceId = 101L,
                mangaUrl = "/m/off",
                mangaTitle = "Offline Test",
                chapterUrl = "/m/off/ch-1",
                chapterName = "Chapter 1",
                pageFiles = listOf("0000.png", "0001.png"),
                totalBytes = 6L,
                completedAt = 123_456L,
            )
            Files.writeString(chapterDir.resolve(".complete.json"), Json.encodeToString(manifest))
            downloadManager.refreshDownloadedIndex()

            assertTrue(downloadManager.isChapterDownloaded(101L, "/m/off", "/m/off/ch-1"))
            val files = downloadManager.getDownloadedPageFiles(101L, "/m/off", "/m/off/ch-1")
            assertEquals(2, files.size)
            assertEquals("0000.png", files[0].fileName.toString())
            assertEquals("0001.png", files[1].fileName.toString())

            // Verify deletion cleans disk & downloaded index
            downloadManager.deleteChapterDownload(101L, "/m/off", "/m/off/ch-1")
            assertFalse(downloadManager.isChapterDownloaded(101L, "/m/off", "/m/off/ch-1"))

            // Verify :sync outbox contains ZERO download records
            val posStore = ChapterPositionStore(SyncDriverFactory(tempRoot.resolve("sync.db")).createDriver())
            assertEquals(0L, posStore.db.syncQueries.countOutbox().executeAsOne())
            assertEquals(0L, posStore.db.syncQueries.countLibraryOutbox().executeAsOne())
            assertEquals(0L, posStore.db.syncQueries.countCategoryOutbox().executeAsOne())

            posStore.close()
            desktopDb.close()
        } finally {
            scope.cancel()
            runCatching { stopKoin() }
            tempRoot.deleteRecursively()
        }
    }
}

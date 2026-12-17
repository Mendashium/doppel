package yokai.desktop

import android.content.Context
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import java.io.File
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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
import yokai.desktop.extensions.DesktopRepoManager
import yokai.desktop.extensions.InstallResult
import yokai.desktop.extensions.SourcePrefUiItem
import yokai.desktop.extensions.SourcePreferencesSupport

@OptIn(ExperimentalPathApi::class, ExperimentalSerializationApi::class)
class Stage2VerificationTest {

    @Test
    fun repositoryLibraryAndProgressSurviveRestartAndSourcePreferencesPersist() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-stage2-test-")
        val dbPath = tempRoot.resolve("test.db")
        val compatRoot = tempRoot.resolve("compat")

        try {
            AndroidCompatInitializer(compatRoot).init()
            val app = DesktopRuntimeApplication()
            val koinApp = startKoin {
                modules(
                    androidCompatModule(),
                    module {
                        single<android.app.Application> { app }
                        single<eu.kanade.tachiyomi.core.preference.PreferenceStore> {
                            eu.kanade.tachiyomi.core.preference.DesktopPreferenceStore(
                                get<Context>().getSharedPreferences("test_prefs", Context.MODE_PRIVATE),
                            )
                        }
                        single { NetworkPreferences(get(), verboseLogging = false) }
                        single { NetworkHelper(get(), get()) }
                    },
                )
            }
            AndroidCompat().startApp(app)
            val context: Context = koinApp.koin.get()
            val network: NetworkHelper = koinApp.koin.get()
            val androidFiles: AndroidFiles = koinApp.koin.get()

            // 1. Verify library + chapter reading progress survive DB close & reopen (simulated restart).
            val repo1 = DesktopRepository(dbPath)
            val mangaRow = repo1.getOrCreateManga(
                sourceId = 12345L,
                sManga = SManga.create().apply {
                    url = "/series/test-manga"
                    title = "Test Manga"
                    description = "Test synopsis"
                    status = SManga.ONGOING
                },
                initialized = true,
            )
            repo1.setFavorite(mangaRow._id, true)
            val syncedChapters = repo1.syncChapters(
                mangaRow,
                listOf(
                    SChapter.create().apply {
                        url = "/ch/2"
                        name = "Chapter 2"
                        chapter_number = 2f
                    },
                    SChapter.create().apply {
                        url = "/ch/1"
                        name = "Chapter 1"
                        chapter_number = 1f
                    },
                ),
            )
            val ch1 = syncedChapters.first { it.url == "/ch/1" }
            repo1.saveChapterProgress(ch1._id, lastPageRead = 14, read = false)
            repo1.close()

            val repo2 = DesktopRepository(dbPath)
            val favs = repo2.getMangaById(mangaRow._id)
            assertNotNull(favs)
            assertTrue(favs!!.favorite)
            val reloadedCh1 = repo2.getChapter(ch1._id)
            assertNotNull(reloadedCh1)
            assertEquals(14L, reloadedCh1!!.last_page_read)

            // 2. Verify ConfigurableSource preference screen + SharedPreferences persistence.
            val fakeSource = object : ConfigurableSource {
                override val id: Long = 12345L
                override val name: String = "FakeSource"
                override val supportsLatest: Boolean = false
                override suspend fun getPopularManga(page: Int): MangasPage = MangasPage(emptyList(), false)
                override suspend fun getLatestUpdates(page: Int): MangasPage = MangasPage(emptyList(), false)
                override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
                    MangasPage(emptyList(), false)
                override suspend fun getMangaUpdate(
                    manga: SManga,
                    chapters: List<SChapter>,
                    fetchDetails: Boolean,
                    fetchChapters: Boolean,
                ): SMangaUpdate = SMangaUpdate(manga, chapters)
                override suspend fun getMangaDetails(manga: SManga): SManga = manga
                override suspend fun getChapterList(manga: SManga): List<SChapter> = emptyList()
                override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()
                override fun setupPreferenceScreen(screen: PreferenceScreen) {
                    val sw = SwitchPreferenceCompat(screen.context).apply {
                        key = "hd_images"
                        title = "High resolution"
                        setDefaultValue(false)
                    }
                    screen.addPreference(sw)
                }
            }
            val (screen, items) = SourcePreferencesSupport.buildItems(context, fakeSource)
            assertEquals(1, items.size)
            val swItem = items.first() as SourcePrefUiItem.Switch
            assertEquals(false, swItem.checked)
            assertTrue(SourcePreferencesSupport.updatePreference(swItem.preference, true))
            val updatedItems = SourcePreferencesSupport.readItems(screen)
            assertEquals(true, (updatedItems.first() as SourcePrefUiItem.Switch).checked)

            // 3. Verify APK signature inspection + explicit trust gate + uninstall on local APK if cached.
            val loader = DesktopExtensionLoader(androidFiles, network)
            val manager = DesktopRepoManager(
                network = network,
                protoBuf = ProtoBuf,
                json = Json { ignoreUnknownKeys = true },
                loader = loader,
                repository = repo2,
            )
            val cachedWeebCentralApk = File(
                "build/stage1-androidcompat/packages/eu.kanade.tachiyomi.extension.en.weebcentral/package.apk",
            )
            if (cachedWeebCentralApk.exists()) {
                val staged = File(loader.packageDir("eu.kanade.tachiyomi.extension.en.weebcentral"), "staged.apk")
                staged.parentFile?.mkdirs()
                cachedWeebCentralApk.copyTo(staged, overwrite = true)
                val inspected = loader.inspectApk(staged)
                assertEquals(64, inspected.signatureFingerprint.length)
                val pending = InstallResult.NeedsTrustConfirmation(
                    inspected = inspected,
                    stagedApk = staged,
                    repoUrl = "local-test",
                    repoFingerprint = "",
                    previousFingerprint = null,
                )
                val loaded = manager.confirmTrustAndInstall(pending)
                assertTrue(loaded.sources.isNotEmpty())
                manager.uninstall(loaded.pkgName)
                assertNull(repo2.getInstalledExtension(loaded.pkgName))
            }

            repo2.close()
            stopKoin()
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

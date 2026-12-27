package yokai.desktop

import eu.kanade.tachiyomi.source.model.SManga
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import yokai.desktop.data.DesktopLocalSyncBridge
import yokai.desktop.data.DesktopRepository
import yokai.sync.ChapterPositionStore
import yokai.sync.RemoteCategoryRecord
import yokai.sync.RemoteLibraryEntry
import yokai.sync.SyncDriverFactory

@OptIn(ExperimentalPathApi::class)
class Stage4LibrarySyncTest {

    @Test
    fun legacyStage3DesktopDbMigratesCleanlyAndSyncBridgeHandlesAddRemoveAndCategories() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-stage4-test-")
        val desktopDb = tempRoot.resolve("yokai-desktop.db")
        val syncDb = tempRoot.resolve("yokai-sync.db")

        try {
            // Seed a legacy progress-only DB (without category / manga_category tables) and user_version = 0.
            DriverManager.getConnection("jdbc:sqlite:${desktopDb.toAbsolutePath()}").use { conn ->
                conn.createStatement().use { st ->
                    st.execute(
                        """
                        CREATE TABLE extension_repo (
                            base_url TEXT NOT NULL PRIMARY KEY,
                            name TEXT NOT NULL,
                            short_name TEXT,
                            website TEXT NOT NULL,
                            signing_key_fingerprint TEXT NOT NULL UNIQUE
                        );
                        """.trimIndent(),
                    )
                    st.execute(
                        """
                        CREATE TABLE trusted_extension (
                            pkg_name TEXT NOT NULL PRIMARY KEY,
                            name TEXT NOT NULL,
                            version_name TEXT NOT NULL,
                            version_code INTEGER NOT NULL,
                            lib_version REAL NOT NULL,
                            signature_fingerprint TEXT NOT NULL,
                            repo_url TEXT NOT NULL,
                            installed_at INTEGER NOT NULL
                        );
                        """.trimIndent(),
                    )
                    st.execute(
                        """
                        CREATE TABLE manga (
                            _id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                            source INTEGER NOT NULL,
                            url TEXT NOT NULL,
                            title TEXT NOT NULL,
                            artist TEXT,
                            author TEXT,
                            description TEXT,
                            genres TEXT,
                            status INTEGER NOT NULL DEFAULT 0,
                            thumbnail_url TEXT,
                            favorite INTEGER NOT NULL DEFAULT 0,
                            last_update INTEGER NOT NULL DEFAULT 0,
                            date_added INTEGER NOT NULL DEFAULT 0,
                            initialized INTEGER NOT NULL DEFAULT 0,
                            UNIQUE(source, url)
                        );
                        """.trimIndent(),
                    )
                    st.execute(
                        """
                        CREATE TABLE chapter (
                            _id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                            manga_id INTEGER NOT NULL,
                            url TEXT NOT NULL,
                            name TEXT NOT NULL,
                            scanlator TEXT,
                            read INTEGER NOT NULL DEFAULT 0,
                            bookmark INTEGER NOT NULL DEFAULT 0,
                            last_page_read INTEGER NOT NULL DEFAULT 0,
                            chapter_number REAL NOT NULL DEFAULT -1.0,
                            source_order INTEGER NOT NULL DEFAULT 0,
                            date_fetch INTEGER NOT NULL DEFAULT 0,
                            date_upload INTEGER NOT NULL DEFAULT 0,
                            UNIQUE(manga_id, url)
                        );
                        """.trimIndent(),
                    )
                }
            }

            val repo = DesktopRepository(desktopDb)
            val posStore = ChapterPositionStore(SyncDriverFactory(syncDb).createDriver())
            val bridge = DesktopLocalSyncBridge(repo, posStore)

            // Verify existing manga insert + remote category + remote library add/remove work post-migration
            val localManga = repo.getOrCreateManga(
                sourceId = 55L,
                sManga = SManga.create().apply {
                    url = "/m/local"
                    title = "Preexisting Manga"
                },
                initialized = true,
            )
            repo.setFavorite(localManga._id, true)
            val actionCat = repo.createCategory("Action")

            val catSnapshots = bridge.snapshotExistingCategories()
            assertEquals(1, catSnapshots.size)
            assertEquals("Action", catSnapshots.single().name)

            // Simulate remote category rename matching legacy normalized name
            val legacyCatId = bridge.applyRemoteCategory(
                RemoteCategoryRecord(
                    syncId = yokai.sync.CategoryIdGenerator.deriveLegacySyncId("  action "),
                    name = "Top Action",
                    sortOrder = 0,
                    flags = 0,
                    deleted = false,
                    revision = 1,
                    seq = 1,
                    editedAt = 1_000L,
                    updatedBy = "dev_phone",
                ),
                existingLocalId = null,
            )
            assertEquals(actionCat._id, legacyCatId)
            assertEquals("Top Action", repo.getCategoryById(actionCat._id)!!.name)

            // Simulate remote library addition from Phone that Desktop never browsed before
            bridge.applyRemoteLibraryEntry(
                RemoteLibraryEntry(
                    sourceId = 77L,
                    mangaUrl = "/m/from-phone",
                    inLibrary = true,
                    dateAdded = 2_000L,
                    title = "Phone Manga",
                    author = "Author X",
                    thumbnailUrl = "https://example.org/cover.jpg",
                    revision = 1,
                    seq = 2,
                    editedAt = 2_000L,
                    updatedBy = "dev_phone",
                ),
                mappedLocalCategoryIds = listOf(actionCat._id),
            )
            val favs = bridge.snapshotExistingLibraryEntries()
            assertEquals(2, favs.size)
            val phoneEntry = favs.first { it.mangaUrl == "/m/from-phone" }
            assertEquals(listOf(actionCat._id), phoneEntry.localCategoryIds)
            // Slim library markers omit heavy metadata fields.
            assertEquals(null, phoneEntry.author)
            assertEquals(null, phoneEntry.thumbnailUrl)

            // Non-library manga chapters must NOT be collected during initial progress snapshot.
            val nonLibManga = repo.getOrCreateManga(
                77L,
                eu.kanade.tachiyomi.source.model.SManga.create().apply {
                    url = "/m/non-library"
                    title = "Non Library"
                },
                initialized = true,
            )
            val nonLibChapters = repo.syncChapters(
                nonLibManga,
                listOf(
                    eu.kanade.tachiyomi.source.model.SChapter.create().apply {
                        url = "/c/non-lib-1"
                        name = "Ch 1"
                    },
                ),
            )
            repo.saveChapterProgress(nonLibChapters.first()._id, lastPageRead = 5, read = true)
            val progressSnapshots = bridge.snapshotExistingProgress()
            assertFalse(progressSnapshots.any { it.mangaUrl == "/m/non-library" })

            // Simulate remote deletion marker from Phone
            bridge.applyRemoteLibraryEntry(
                RemoteLibraryEntry(
                    sourceId = 77L,
                    mangaUrl = "/m/from-phone",
                    inLibrary = false,
                    dateAdded = 2_000L,
                    title = "Phone Manga",
                    revision = 2,
                    seq = 3,
                    editedAt = 3_000L,
                    updatedBy = "dev_phone",
                ),
                mappedLocalCategoryIds = emptyList(),
            )
            val afterRemoval = bridge.snapshotExistingLibraryEntries()
            assertFalse(afterRemoval.any { it.mangaUrl == "/m/from-phone" })
            assertTrue(afterRemoval.any { it.mangaUrl == "/m/local" })

            posStore.close()
            repo.close()
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

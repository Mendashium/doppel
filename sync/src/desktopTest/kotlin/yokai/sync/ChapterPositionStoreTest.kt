package yokai.sync

import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalPathApi::class)
class ChapterPositionStoreTest {

    @Test
    fun resolveRestoreIgnoresStaleOffsetWhenPageDoesNotMatch() {
        val stale = SavedChapterPosition(pageNumber = 2, offsetFraction = 0.72f, updatedAt = 100L)
        val resolved = ChapterPositionStore.resolveRestorePosition(savedLastPage = 5, syncPosition = stale)
        assertEquals(5, resolved.pageNumber)
        assertEquals(0f, resolved.offsetFraction)
    }

    @Test
    fun resolveRestorePreservesOffsetFractionWhenPageMatchesAndPersistsAcrossReopen() = runBlocking {
        val tempDir = Files.createTempDirectory("yokai-sync-test-")
        val dbPath = tempDir.resolve("sync.db")
        try {
            val store1 = ChapterPositionStore(SyncDriverFactory(dbPath).createDriver())
            store1.savePosition(
                sourceId = 99L,
                mangaUrl = "/manga/tower",
                chapterUrl = "/ch/12",
                pageNumber = 4,
                offsetFraction = 0.635f,
                updatedAt = 1234L,
            )
            store1.close()

            val store2 = ChapterPositionStore(SyncDriverFactory(dbPath).createDriver())
            val loaded = store2.getPosition(99L, "/manga/tower", "/ch/12")
            assertNotNull(loaded)
            val resolved = ChapterPositionStore.resolveRestorePosition(savedLastPage = 4, syncPosition = loaded)
            assertEquals(4, resolved.pageNumber)
            assertEquals(0.635f, resolved.offsetFraction, 0.0001f)
            store2.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

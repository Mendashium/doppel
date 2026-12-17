package yokai.desktop

import android.content.Context
import eu.kanade.tachiyomi.core.preference.DesktopPreferenceStore
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import xyz.nulldev.androidcompat.AndroidCompat
import xyz.nulldev.androidcompat.AndroidCompatInitializer
import xyz.nulldev.androidcompat.androidCompatModule
import yokai.desktop.data.DesktopRepository
import yokai.desktop.ui.DesktopReaderMath
import yokai.sync.ChapterPositionStore
import yokai.sync.SyncDriverFactory

@OptIn(ExperimentalPathApi::class)
class Stage2bLongStripTest {

    @Test
    fun offsetFractionPreservesRelativeSpotAcrossWindowResize() {
        val initialHeightPx = 3000
        val scrollOffsetPx = 1350
        val fraction = DesktopReaderMath.computeOffsetFraction(scrollOffsetPx, initialHeightPx)
        assertEquals(0.45f, fraction, 0.0001f)

        val narrowerWindowHeightPx = 1800
        val restoredOffsetPx = DesktopReaderMath.computeRestoreOffsetPx(fraction, narrowerWindowHeightPx)
        assertEquals(810, restoredOffsetPx)

        val widerWindowHeightPx = 4200
        val widenedOffsetPx = DesktopReaderMath.computeRestoreOffsetPx(fraction, widerWindowHeightPx)
        assertEquals(1890, widenedOffsetPx)

        assertEquals(0, DesktopReaderMath.computeRestoreOffsetPx(0.5f, 0))
        assertEquals(999, DesktopReaderMath.computeRestoreOffsetPx(1.5f, 1000))
    }

    @Test
    fun slidingMemoryWindowEvictsDistantPagesAndCapsCount() {
        val prefetch = DesktopReaderMath.computePrefetchWindow(
            visibleRange = 5..7,
            totalPages = 30,
            beforeCount = 2,
            afterCount = 3,
        )
        assertEquals(3..10, prefetch)

        val loaded = (0..19).toSet()
        val toEvict = DesktopReaderMath.selectEvictionIndices(
            loadedIndices = loaded,
            visibleRange = 9..10,
            keepMargin = 3,
            maxCached = 6,
        )
        val remaining = loaded - toEvict.toSet()
        assertTrue(remaining.size <= 6, "Expected cached bitmaps <= 6 but had ${remaining.size}")
        assertTrue(9 in remaining && 10 in remaining, "Visible pages must not be evicted")
    }

    @Test
    fun endOfChapterDetectionMarksReadOnlyAtBottomOfLastPage() {
        assertFalse(
            DesktopReaderMath.isLongStripAtEnd(
                lastPageIndex = 24,
                lastVisibleIndex = 20,
                lastVisibleBottomPx = 900,
                viewportBottomPx = 900,
                canScrollForward = true,
            ),
        )
        assertFalse(
            DesktopReaderMath.isLongStripAtEnd(
                lastPageIndex = 24,
                lastVisibleIndex = 24,
                lastVisibleBottomPx = 2200,
                viewportBottomPx = 900,
                canScrollForward = true,
            ),
        )
        assertTrue(
            DesktopReaderMath.isLongStripAtEnd(
                lastPageIndex = 24,
                lastVisibleIndex = 24,
                lastVisibleBottomPx = 900,
                viewportBottomPx = 900,
                canScrollForward = false,
            ),
        )
    }

    @Test
    fun syncPositionAndReaderPreferencesSurviveRestartAndRespectStalePageMismatch() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-stage2b-test-")
        val desktopDb = tempRoot.resolve("yokai-desktop.db")
        val syncDb = tempRoot.resolve("yokai-sync.db")
        val compatRoot = tempRoot.resolve("compat")

        try {
            AndroidCompatInitializer(compatRoot).init()
            val app = DesktopRuntimeApplication()
            val koin = startKoin {
                modules(androidCompatModule())
            }
            AndroidCompat().startApp(app)
            val context: Context = koin.koin.get()

            // Session 1: write reader prefs + repository chapter progress + sync fractional position.
            val prefStore1 = DesktopPreferenceStore(context.getSharedPreferences("stage2b_prefs", Context.MODE_PRIVATE))
            val readerPrefs1 = DesktopReaderPreferences(prefStore1)
            readerPrefs1.readerMode.set(DesktopReaderMode.LONG_STRIP)
            readerPrefs1.longStripMaxWidthDp.set(740)
            readerPrefs1.readerBackground.set(DesktopReaderBackground.BLACK)

            val repo1 = DesktopRepository(desktopDb)
            val manga = repo1.getOrCreateManga(
                sourceId = 9001L,
                sManga = SManga.create().apply {
                    url = "/series/webtoon"
                    title = "Webtoon Test"
                },
                initialized = true,
            )
            val chapters = repo1.syncChapters(
                manga,
                listOf(
                    SChapter.create().apply {
                        url = "/series/webtoon/ch-1"
                        name = "Episode 1"
                        chapter_number = 1f
                    },
                ),
            )
            val chapter = chapters.single()
            repo1.saveChapterProgress(chapter._id, lastPageRead = 4, read = false)

            val posStore1 = ChapterPositionStore(SyncDriverFactory(syncDb).createDriver())
            posStore1.savePosition(
                sourceId = manga.source,
                mangaUrl = manga.url,
                chapterUrl = chapter.url,
                pageNumber = 4,
                offsetFraction = 0.625f,
            )
            posStore1.close()
            repo1.close()

            // Session 2: reopen both DBs + prefs (simulating app restart).
            val prefStore2 = DesktopPreferenceStore(context.getSharedPreferences("stage2b_prefs", Context.MODE_PRIVATE))
            val readerPrefs2 = DesktopReaderPreferences(prefStore2)
            assertEquals(DesktopReaderMode.LONG_STRIP, readerPrefs2.readerMode.get())
            assertEquals(740, readerPrefs2.longStripMaxWidthDp.get())
            assertEquals(DesktopReaderBackground.BLACK, readerPrefs2.readerBackground.get())

            val repo2 = DesktopRepository(desktopDb)
            val posStore2 = ChapterPositionStore(SyncDriverFactory(syncDb).createDriver())
            val reopenedChapter = repo2.getChapter(chapter._id)!!
            val syncPos = posStore2.getPosition(manga.source, manga.url, reopenedChapter.url)

            val matchingRestore = ChapterPositionStore.resolveRestorePosition(
                savedLastPage = reopenedChapter.last_page_read.toInt(),
                syncPosition = syncPos,
            )
            assertEquals(4, matchingRestore.pageNumber)
            assertEquals(0.625f, matchingRestore.offsetFraction, 0.0001f)

            // If desktop chapter DB was updated elsewhere (e.g., last_page_read = 0 or 9), ignore stale fraction.
            val mismatchedRestore = ChapterPositionStore.resolveRestorePosition(
                savedLastPage = 9,
                syncPosition = syncPos,
            )
            assertEquals(9, mismatchedRestore.pageNumber)
            assertEquals(0f, mismatchedRestore.offsetFraction, 0.0001f)

            // Reaching bottom marks chapter read while updating position.
            repo2.saveChapterProgress(reopenedChapter._id, lastPageRead = 24, read = true)
            assertTrue(repo2.getChapter(reopenedChapter._id)!!.read)

            posStore2.close()
            repo2.close()
        } finally {
            runCatching { stopKoin() }
            tempRoot.deleteRecursively()
        }
    }
}

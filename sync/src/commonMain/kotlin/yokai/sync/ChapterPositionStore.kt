package yokai.sync

import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import yokai.sync.db.SyncDatabase

expect class SyncDriverFactory {
    fun createDriver(): SqlDriver
}

data class SavedChapterPosition(
    val pageNumber: Int,
    val offsetFraction: Float,
    val updatedAt: Long = 0L,
)

class ChapterPositionStore(
    driver: SqlDriver,
) : AutoCloseable {
    private val activeDriver = driver
    val db = SyncDatabase(driver)
    private val q = db.syncQueries

    suspend fun getPosition(
        sourceId: Long,
        mangaUrl: String,
        chapterUrl: String,
    ): SavedChapterPosition? = withContext(Dispatchers.IO) {
        q.selectPosition(sourceId, mangaUrl, chapterUrl).executeAsOneOrNull()?.let { row ->
            SavedChapterPosition(
                pageNumber = row.page_number.toInt().coerceAtLeast(0),
                offsetFraction = row.offset_fraction.toFloat().coerceIn(0f, 1f),
                updatedAt = row.updated_at,
            )
        }
    }

    suspend fun savePosition(
        sourceId: Long,
        mangaUrl: String,
        chapterUrl: String,
        pageNumber: Int,
        offsetFraction: Float,
        updatedAt: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.IO) {
        q.upsertPosition(
            source_id = sourceId,
            manga_url = mangaUrl,
            chapter_url = chapterUrl,
            page_number = pageNumber.coerceAtLeast(0).toLong(),
            offset_fraction = offsetFraction.coerceIn(0f, 1f).toDouble(),
            updated_at = updatedAt,
        )
    }

    suspend fun clearPosition(
        sourceId: Long,
        mangaUrl: String,
        chapterUrl: String,
    ) = withContext(Dispatchers.IO) {
        q.deletePosition(sourceId, mangaUrl, chapterUrl)
    }

    override fun close() {
        activeDriver.close()
    }

    companion object {
        /**
         * Returns the effective restore target for a chapter.
         * If [syncPosition] does not match [savedLastPage], its fractional offset belongs to a
         * different page and is ignored (restoring cleanly to offset 0 of [savedLastPage]).
         */
        fun resolveRestorePosition(
            savedLastPage: Int,
            syncPosition: SavedChapterPosition?,
        ): SavedChapterPosition {
            val clampedPage = savedLastPage.coerceAtLeast(0)
            if (syncPosition == null || syncPosition.pageNumber != clampedPage) {
                return SavedChapterPosition(pageNumber = clampedPage, offsetFraction = 0f, updatedAt = 0L)
            }
            return SavedChapterPosition(
                pageNumber = clampedPage,
                offsetFraction = syncPosition.offsetFraction.coerceIn(0f, 1f),
                updatedAt = syncPosition.updatedAt,
            )
        }
    }
}

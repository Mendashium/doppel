package yokai.desktop.data

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import yokai.desktop.db.Category
import yokai.desktop.db.Chapter
import yokai.desktop.db.DesktopDatabase
import yokai.desktop.db.Extension_repo
import yokai.desktop.db.Manga
import yokai.desktop.db.Manga_category
import yokai.desktop.db.SelectLibraryChapterStats
import yokai.desktop.db.Trusted_extension
import yokai.domain.chapter.services.ChapterRecognition
import yokai.sync.CategoryIdGenerator
import yokai.sync.ChapterPositionStore
import yokai.sync.ChapterProgressSnapshot
import yokai.sync.LocalCategorySnapshot
import yokai.sync.LocalLibrarySnapshot
import yokai.sync.RemoteCategoryRecord
import yokai.sync.RemoteChapterProgress
import yokai.sync.RemoteLibraryEntry
import yokai.sync.SyncLocalChapterBridge

class DesktopRepository(dbPath: Path) {
    private val driver = JdbcSqliteDriver("jdbc:sqlite:${dbPath.toAbsolutePath()}").apply {
        execute(null, "PRAGMA foreign_keys = ON;", 0)
        val schemaVersion = DesktopDatabase.Schema.version
        val currentVersion = runCatching {
            executeQuery(
                null,
                "PRAGMA user_version;",
                { cursor ->
                    if (cursor.next().value) {
                        app.cash.sqldelight.db.QueryResult.Value(cursor.getLong(0) ?: 0L)
                    } else {
                        app.cash.sqldelight.db.QueryResult.Value(0L)
                    }
                },
                0,
            ).value
        }.getOrDefault(0L)

        if (currentVersion == 0L) {
            val hasMangaTable = runCatching {
                executeQuery(
                    null,
                    "SELECT name FROM sqlite_master WHERE type='table' AND name='manga';",
                    { cursor -> app.cash.sqldelight.db.QueryResult.Value(cursor.next().value) },
                    0,
                ).value
            }.getOrDefault(false)

            if (!hasMangaTable) {
                DesktopDatabase.Schema.create(this)
            } else if (schemaVersion > 1L) {
                DesktopDatabase.Schema.migrate(this, 1L, schemaVersion)
            }
            execute(null, "PRAGMA user_version=$schemaVersion;", 0)
        } else if (currentVersion < schemaVersion) {
            DesktopDatabase.Schema.migrate(this, currentVersion, schemaVersion)
            execute(null, "PRAGMA user_version=$schemaVersion;", 0)
        }
    }

    val db = DesktopDatabase(driver)
    private val q = db.desktopQueries

    fun observeRepos(): Flow<List<Extension_repo>> =
        q.selectAllRepos().asFlow().mapToList(Dispatchers.IO)

    fun observeInstalledExtensions(): Flow<List<Trusted_extension>> =
        q.selectAllInstalledExtensions().asFlow().mapToList(Dispatchers.IO)

    fun observeLibraryMangas(): Flow<List<Manga>> =
        q.selectFavoriteMangas().asFlow().mapToList(Dispatchers.IO)

    fun observeLibraryStats(): Flow<List<SelectLibraryChapterStats>> =
        q.selectLibraryChapterStats().asFlow().mapToList(Dispatchers.IO)

    fun observeChapters(mangaId: Long): Flow<List<Chapter>> =
        q.selectChaptersByMangaId(mangaId).asFlow().mapToList(Dispatchers.IO)

    fun observeCategories(): Flow<List<Category>> =
        q.selectAllCategories().asFlow().mapToList(Dispatchers.IO)

    fun observeAllMangaCategories(): Flow<List<Manga_category>> =
        q.selectAllMangaCategories().asFlow().mapToList(Dispatchers.IO)

    suspend fun getRepos(): List<Extension_repo> = withContext(Dispatchers.IO) {
        q.selectAllRepos().executeAsList()
    }

    suspend fun upsertRepo(
        baseUrl: String,
        name: String,
        shortName: String?,
        website: String,
        signingKeyFingerprint: String,
    ) = withContext(Dispatchers.IO) {
        q.upsertRepo(baseUrl, name, shortName, website, signingKeyFingerprint)
    }

    suspend fun deleteRepo(baseUrl: String) = withContext(Dispatchers.IO) {
        q.deleteRepo(baseUrl)
    }

    suspend fun getInstalledExtensions(): List<Trusted_extension> = withContext(Dispatchers.IO) {
        q.selectAllInstalledExtensions().executeAsList()
    }

    suspend fun getInstalledExtension(pkgName: String): Trusted_extension? = withContext(Dispatchers.IO) {
        q.selectInstalledExtension(pkgName).executeAsOneOrNull()
    }

    suspend fun upsertInstalledExtension(
        pkgName: String,
        name: String,
        versionName: String,
        versionCode: Long,
        libVersion: Double,
        signatureFingerprint: String,
        repoUrl: String,
    ) = withContext(Dispatchers.IO) {
        q.upsertInstalledExtension(
            pkg_name = pkgName,
            name = name,
            version_name = versionName,
            version_code = versionCode,
            lib_version = libVersion,
            signature_fingerprint = signatureFingerprint,
            repo_url = repoUrl,
            installed_at = System.currentTimeMillis(),
        )
    }

    suspend fun deleteInstalledExtension(pkgName: String) = withContext(Dispatchers.IO) {
        q.deleteInstalledExtension(pkgName)
    }

    suspend fun getMangaById(id: Long): Manga? = withContext(Dispatchers.IO) {
        q.selectMangaById(id).executeAsOneOrNull()
    }

    suspend fun getMangaBySourceAndUrl(sourceId: Long, url: String): Manga? = withContext(Dispatchers.IO) {
        q.selectMangaBySourceAndUrl(sourceId, url).executeAsOneOrNull()
    }

    suspend fun getFavoriteMangas(): List<Manga> = withContext(Dispatchers.IO) {
        q.selectFavoriteMangas().executeAsList()
    }

    suspend fun getOrCreateManga(sourceId: Long, sManga: SManga, initialized: Boolean): Manga =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val genresText = sManga.getGenres()?.joinToString(", ") ?: sManga.genre
            q.upsertMangaFromBrowse(
                source = sourceId,
                url = sManga.url,
                title = sManga.title.ifBlank { "Untitled" },
                artist = sManga.artist,
                author = sManga.author,
                description = sManga.description,
                genres = genresText,
                status = sManga.status.toLong(),
                thumbnail_url = sManga.thumbnail_url,
                favorite = false,
                last_update = if (initialized) now else 0L,
                date_added = 0L,
                initialized = initialized,
            )
            q.selectMangaBySourceAndUrl(sourceId, sManga.url).executeAsOne()
        }

    suspend fun setFavorite(mangaId: Long, favorite: Boolean): Manga? = withContext(Dispatchers.IO) {
        q.setMangaFavorite(
            favorite = favorite,
            date_added = if (favorite) System.currentTimeMillis() else 0L,
            id = mangaId,
        )
        q.selectMangaById(mangaId).executeAsOneOrNull()
    }

    suspend fun syncChapters(manga: Manga, remoteChapters: List<SChapter>): List<Chapter> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val sManga = SManga.create().apply {
                url = manga.url
                title = manga.title
            }
            db.transaction {
                remoteChapters.forEachIndexed { idx, ch ->
                    val parsedNum = if (ch.chapter_number >= 0f) {
                        ch.chapter_number.toDouble()
                    } else {
                        ChapterRecognition.parseChapterNumber(manga.title, ch.name).toDouble()
                    }
                    q.upsertChapter(
                        manga_id = manga._id,
                        url = ch.url,
                        name = ch.name.ifBlank { "Chapter ${idx + 1}" },
                        scanlator = ch.scanlator,
                        chapter_number = parsedNum,
                        source_order = idx.toLong(),
                        date_fetch = now,
                        date_upload = ch.date_upload,
                    )
                }
            }
            q.selectChaptersByMangaId(manga._id).executeAsList()
        }

    suspend fun getChapters(mangaId: Long): List<Chapter> = withContext(Dispatchers.IO) {
        q.selectChaptersByMangaId(mangaId).executeAsList()
    }

    suspend fun getChapter(chapterId: Long): Chapter? = withContext(Dispatchers.IO) {
        q.selectChapterById(chapterId).executeAsOneOrNull()
    }

    suspend fun saveChapterProgress(chapterId: Long, lastPageRead: Int, read: Boolean) =
        withContext(Dispatchers.IO) {
            q.updateChapterProgress(
                last_page_read = lastPageRead.toLong().coerceAtLeast(0L),
                read = read,
                id = chapterId,
            )
        }

    suspend fun toggleBookmark(chapterId: Long, bookmark: Boolean) = withContext(Dispatchers.IO) {
        q.updateChapterBookmark(bookmark = bookmark, id = chapterId)
    }

    suspend fun snapshotAllChaptersForSync(positionStore: ChapterPositionStore): List<ChapterProgressSnapshot> {
        val rows = withContext(Dispatchers.IO) {
            q.selectAllMangaChaptersForSync().executeAsList()
        }
        return rows.map { row ->
            val savedPage = row.last_page_read.toInt().coerceAtLeast(0)
            val savedPos = positionStore.getPosition(row.source, row.manga_url, row.chapter_url)
            val effective = ChapterPositionStore.resolveRestorePosition(savedPage, savedPos)
            ChapterProgressSnapshot(
                sourceId = row.source,
                mangaUrl = row.manga_url,
                chapterUrl = row.chapter_url,
                read = row.read,
                bookmark = row.bookmark,
                pageNumber = effective.pageNumber,
                offsetFraction = effective.offsetFraction,
            )
        }
    }

    suspend fun applyRemoteChapterProgress(remote: RemoteChapterProgress): Boolean = withContext(Dispatchers.IO) {
        val match = q.selectChapterByMangaSourceAndUrl(
            source = remote.sourceId,
            manga_url = remote.mangaUrl,
            chapter_url = remote.chapterUrl,
        ).executeAsOneOrNull() ?: return@withContext false

        q.applyRemoteChapterProgressById(
            read = remote.read,
            bookmark = remote.bookmark,
            last_page_read = remote.pageNumber.toLong().coerceAtLeast(0L),
            id = match._id,
        )
        true
    }

    suspend fun getCategories(): List<Category> = withContext(Dispatchers.IO) {
        q.selectAllCategories().executeAsList()
    }

    suspend fun getCategoryById(id: Long): Category? = withContext(Dispatchers.IO) {
        q.selectCategoryById(id).executeAsOneOrNull()
    }

    suspend fun getCategoryIdsForManga(mangaId: Long): List<Long> = withContext(Dispatchers.IO) {
        q.selectCategoryIdsForManga(mangaId).executeAsList()
    }

    suspend fun createCategory(name: String): Category = withContext(Dispatchers.IO) {
        val nextOrder = (q.selectAllCategories().executeAsList().maxOfOrNull { it.sort_order } ?: -1L) + 1L
        val insertedId = db.transactionWithResult {
            q.insertCategory(name = name.trim(), sort_order = nextOrder, flags = 0L)
            q.selectLastInsertedRowId().executeAsOne()
        }
        q.selectCategoryById(insertedId).executeAsOne()
    }

    suspend fun updateCategory(id: Long, name: String, sortOrder: Long, flags: Long): Category? =
        withContext(Dispatchers.IO) {
            q.updateCategory(name = name.trim(), sort_order = sortOrder, flags = flags, id = id)
            q.selectCategoryById(id).executeAsOneOrNull()
        }

    suspend fun deleteCategory(id: Long) = withContext(Dispatchers.IO) {
        q.deleteCategory(id)
    }

    suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) = withContext(Dispatchers.IO) {
        db.transaction {
            q.deleteMangaCategoriesByMangaId(mangaId)
            categoryIds.distinct().forEach { catId ->
                q.insertMangaCategory(mangaId, catId)
            }
        }
    }

    suspend fun snapshotCategoriesForSync(): List<LocalCategorySnapshot> = withContext(Dispatchers.IO) {
        q.selectAllCategories().executeAsList().map { row ->
            LocalCategorySnapshot(
                localId = row._id,
                name = row.name,
                sortOrder = row.sort_order.toInt(),
                flags = row.flags.toInt(),
            )
        }
    }

    suspend fun snapshotLibraryEntriesForSync(): List<LocalLibrarySnapshot> = withContext(Dispatchers.IO) {
        val categoryMap = q.selectAllMangaCategories().executeAsList()
            .groupBy(keySelector = { it.manga_id }, valueTransform = { it.category_id })
        q.selectFavoriteMangas().executeAsList().map { manga ->
            LocalLibrarySnapshot(
                sourceId = manga.source,
                mangaUrl = manga.url,
                inLibrary = manga.favorite,
                dateAdded = manga.date_added,
                title = manga.title,
                localCategoryIds = categoryMap[manga._id].orEmpty(),
            )
        }
    }

    suspend fun applyRemoteCategory(
        remote: RemoteCategoryRecord,
        existingLocalId: Long?,
    ): Long? = withContext(Dispatchers.IO) {
        if (remote.deleted) {
            if (existingLocalId != null) {
                q.deleteCategory(existingLocalId)
            }
            return@withContext null
        }

        if (existingLocalId != null && q.selectCategoryById(existingLocalId).executeAsOneOrNull() != null) {
            q.updateCategory(
                name = remote.name,
                sort_order = remote.sortOrder.toLong(),
                flags = remote.flags.toLong(),
                id = existingLocalId,
            )
            return@withContext existingLocalId
        }

        // First-sync match: reuse an existing unmapped pre-sync category with the same normalized name.
        val matchingLegacy = q.selectAllCategories().executeAsList().firstOrNull {
            CategoryIdGenerator.deriveLegacySyncId(it.name) == remote.syncId
        }
        if (matchingLegacy != null) {
            q.updateCategory(
                name = remote.name,
                sort_order = remote.sortOrder.toLong(),
                flags = remote.flags.toLong(),
                id = matchingLegacy._id,
            )
            return@withContext matchingLegacy._id
        }

        db.transactionWithResult {
            q.insertCategory(
                name = remote.name,
                sort_order = remote.sortOrder.toLong(),
                flags = remote.flags.toLong(),
            )
            q.selectLastInsertedRowId().executeAsOne()
        }
    }

    suspend fun applyRemoteLibraryEntry(
        entry: RemoteLibraryEntry,
        mappedLocalCategoryIds: List<Long>,
    ) = withContext(Dispatchers.IO) {
        db.transaction {
            q.upsertMangaFromRemoteSync(
                source = entry.sourceId,
                url = entry.mangaUrl,
                title = entry.title,
                artist = entry.artist,
                author = entry.author,
                description = entry.description,
                genres = entry.genres,
                status = entry.status.toLong(),
                thumbnail_url = entry.thumbnailUrl,
                favorite = entry.inLibrary,
                date_added = entry.dateAdded,
            )
            val mangaRow = q.selectMangaBySourceAndUrl(entry.sourceId, entry.mangaUrl).executeAsOne()
            q.deleteMangaCategoriesByMangaId(mangaRow._id)
            if (entry.inLibrary) {
                mappedLocalCategoryIds.distinct().forEach { catId ->
                    if (q.selectCategoryById(catId).executeAsOneOrNull() != null) {
                        q.insertMangaCategory(mangaRow._id, catId)
                    }
                }
            }
        }
    }

    fun close() {
        runCatching { driver.close() }
    }
}

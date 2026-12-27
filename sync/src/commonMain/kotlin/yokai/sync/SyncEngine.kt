package yokai.sync

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

class SyncEngine(
    private val positionStore: ChapterPositionStore,
    private val configStore: SyncConfigStore,
    private val transport: SyncTransport,
    private val localBridge: SyncLocalChapterBridge,
    private val localLibraryBridge: SyncLocalLibraryBridge? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val q = positionStore.db.syncQueries
    private val syncMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val stringListSerializer = ListSerializer(String.serializer())

    private val _status = MutableStateFlow(SyncStatusSnapshot())
    val status: StateFlow<SyncStatusSnapshot> = _status.asStateFlow()

    private fun countTotalOutbox(): Long =
        q.countCategoryOutbox().executeAsOne() +
            q.countLibraryOutbox().executeAsOne() +
            q.countOutbox().executeAsOne()

    suspend fun refreshStatusSnapshot() = withContext(Dispatchers.IO) {
        q.ensureSyncMeta()
        val meta = q.getSyncMeta().executeAsOne()
        _status.value = _status.value.copy(
            pendingOutboxCount = countTotalOutbox(),
            lastSyncAt = meta.last_sync_at,
            lastSeq = meta.last_seq,
        )
    }

    suspend fun enqueueLocalChange(
        sourceId: Long,
        mangaUrl: String,
        chapterUrl: String,
        read: Boolean,
        bookmark: Boolean,
        pageNumber: Int,
        offsetFraction: Float,
        editedAt: Long = nowMs(),
        isFirstSync: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        q.ensureSyncMeta()
        q.upsertOutbox(
            source_id = sourceId,
            manga_url = mangaUrl,
            chapter_url = chapterUrl,
            read = if (read) 1L else 0L,
            bookmark = if (bookmark) 1L else 0L,
            page_number = pageNumber.coerceAtLeast(0).toLong(),
            offset_fraction = offsetFraction.coerceIn(0f, 1f).toDouble(),
            edited_at = editedAt.coerceAtLeast(0L),
            is_first_sync = if (isFirstSync) 1L else 0L,
        )
        _status.value = _status.value.copy(pendingOutboxCount = countTotalOutbox())
    }

    suspend fun enqueueLocalCategoryChange(
        localId: Long,
        name: String,
        sortOrder: Int,
        flags: Int,
        deleted: Boolean,
        editedAt: Long = nowMs(),
    ) = withContext(Dispatchers.IO) {
        q.ensureSyncMeta()
        val existingSyncId = q.selectCategorySyncIdByLocalId(localId).executeAsOneOrNull()
        if (deleted && existingSyncId == null) {
            return@withContext
        }
        val syncId = existingSyncId ?: run {
            val meta = q.getSyncMeta().executeAsOne()
            val generated = if (meta.library_first_sync_completed == 0L) {
                CategoryIdGenerator.deriveLegacySyncId(name)
            } else {
                CategoryIdGenerator.newRandomSyncId()
            }
            q.upsertCategoryMap(local_id = localId, sync_id = generated, deleted = 0L)
            generated
        }
        if (deleted) {
            q.markCategoryMapDeleted(localId)
        } else {
            q.upsertCategoryMap(local_id = localId, sync_id = syncId, deleted = 0L)
        }
        q.upsertCategoryOutbox(
            sync_id = syncId,
            name = name,
            sort_order = sortOrder.toLong(),
            flags = flags.toLong(),
            deleted = if (deleted) 1L else 0L,
            edited_at = editedAt.coerceAtLeast(0L),
            is_first_sync = 0L,
        )
        _status.value = _status.value.copy(pendingOutboxCount = countTotalOutbox())
    }

    suspend fun enqueueLocalLibraryChange(
        sourceId: Long,
        mangaUrl: String,
        inLibrary: Boolean,
        dateAdded: Long,
        title: String,
        author: String? = null,
        artist: String? = null,
        description: String? = null,
        genres: String? = null,
        status: Int = 0,
        thumbnailUrl: String? = null,
        localCategoryIds: List<Long> = emptyList(),
        editedAt: Long = nowMs(),
    ) = withContext(Dispatchers.IO) {
        q.ensureSyncMeta()
        val syncCatIds = if (inLibrary) {
            localCategoryIds.mapNotNull { localCatId ->
                q.selectCategorySyncIdByLocalId(localCatId).executeAsOneOrNull()
            }.distinct()
        } else {
            emptyList()
        }
        q.upsertLibraryOutbox(
            source_id = sourceId,
            manga_url = mangaUrl,
            in_library = if (inLibrary) 1L else 0L,
            date_added = dateAdded.coerceAtLeast(0L),
            title = title,
            author = author,
            artist = artist,
            description = description,
            genres = genres,
            status = status.toLong(),
            thumbnail_url = thumbnailUrl,
            category_ids_json = json.encodeToString(stringListSerializer, syncCatIds),
            edited_at = editedAt.coerceAtLeast(0L),
            is_first_sync = 0L,
        )
        _status.value = _status.value.copy(pendingOutboxCount = countTotalOutbox())
    }

    suspend fun applyPendingForManga(sourceId: Long, mangaUrl: String): Int = withContext(Dispatchers.IO) {
        val pendingRows = q.selectPendingForManga(sourceId, mangaUrl).executeAsList()
        var appliedCount = 0
        for (row in pendingRows) {
            val remote = RemoteChapterProgress(
                sourceId = row.source_id,
                mangaUrl = row.manga_url,
                chapterUrl = row.chapter_url,
                read = row.read != 0L,
                bookmark = row.bookmark != 0L,
                pageNumber = row.page_number.toInt().coerceAtLeast(0),
                offsetFraction = row.offset_fraction.toFloat().coerceIn(0f, 1f),
                revision = row.revision,
                seq = row.seq,
                editedAt = row.edited_at,
                updatedBy = row.updated_by,
            )
            if (applyRemoteAndSavePosition(remote)) {
                q.deletePendingProgress(row.source_id, row.manga_url, row.chapter_url)
                appliedCount++
            }
        }
        appliedCount
    }

    suspend fun syncNow(): Result<SyncStatusSnapshot> = syncMutex.withLock {
        val config = configStore.load()
        if (!config.isConfigured) {
            refreshStatusSnapshot()
            return@withLock Result.success(_status.value)
        }

        _status.value = _status.value.copy(isSyncing = true, lastError = null)

        val result = runCatching {
            withContext(Dispatchers.IO) {
                q.ensureSyncMeta()
                val meta = q.getSyncMeta().executeAsOne()
                val needChapterFirstSync = meta.first_sync_completed == 0L
                val needLibraryFirstSync =
                    localLibraryBridge != null && meta.library_first_sync_completed == 0L

                if (needChapterFirstSync || needLibraryFirstSync) {
                    // Pull existing server changes first so remote states populate before pre-sync enqueue.
                    val prePulled = pullLoop(config)
                    if (prePulled.isNotEmpty()) {
                        localLibraryBridge?.onRemoteLibrarySynced(prePulled)
                    }
                }

                if (needLibraryFirstSync && localLibraryBridge != null) {
                    prepareLibraryFirstSync(localLibraryBridge)
                    q.markLibraryFirstSyncCompleted()
                }

                if (needChapterFirstSync) {
                    prepareProgressFirstSync()
                    q.markFirstSyncCompleted()
                }

                _status.value = _status.value.copy(pendingOutboxCount = countTotalOutbox())

                pushLoop(config)
                val pulledLibrary = if (configStore.load().isConfigured) {
                    pullLoop(config)
                } else {
                    emptyList()
                }
                if (pulledLibrary.isNotEmpty()) {
                    localLibraryBridge?.onRemoteLibrarySynced(pulledLibrary)
                }
            }
        }

        return@withLock withContext(Dispatchers.IO) {
            q.ensureSyncMeta()
            val meta = q.getSyncMeta().executeAsOne()
            val updatedSnapshot = SyncStatusSnapshot(
                pendingOutboxCount = countTotalOutbox(),
                lastSyncAt = meta.last_sync_at,
                lastSeq = meta.last_seq,
                isSyncing = false,
                lastError = result.exceptionOrNull()?.let { it.message ?: it::class.java.simpleName },
            )
            _status.value = updatedSnapshot
            result.map { updatedSnapshot }
        }
    }

    /** Clears local outboxes, cached remote sync cursors, and resets first-sync flags without deleting manga/progress. */
    suspend fun resetLocalSyncState(): SyncStatusSnapshot = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            positionStore.db.transaction {
                q.ensureSyncMeta()
                q.clearAllProgressOutbox()
                q.clearAllLibraryOutbox()
                q.clearAllCategoryOutbox()
                q.clearAllProgressRemoteState()
                q.clearAllLibraryRemoteState()
                q.clearAllCategoryRemoteState()
                q.clearAllCategoryMap()
                q.clearAllPendingProgress()
                q.resetSyncMeta()
            }
            val updatedSnapshot = SyncStatusSnapshot(
                pendingOutboxCount = 0L,
                lastSyncAt = 0L,
                lastSeq = 0L,
                isSyncing = false,
                lastError = null,
            )
            _status.value = updatedSnapshot
            updatedSnapshot
        }
    }

    private suspend fun prepareLibraryFirstSync(bridge: SyncLocalLibraryBridge) {
        val categories = bridge.snapshotExistingCategories()
        for (cat in categories) {
            val mappedSyncId = q.selectCategorySyncIdByLocalId(cat.localId).executeAsOneOrNull()
                ?: CategoryIdGenerator.deriveLegacySyncId(cat.name).also { derived ->
                    q.upsertCategoryMap(local_id = cat.localId, sync_id = derived, deleted = 0L)
                }
            val alreadyQueued = q.selectCategoryOutboxEditedAt(mappedSyncId).executeAsOneOrNull() != null
            val alreadySynced = q.selectCategoryRemoteState(mappedSyncId).executeAsOneOrNull() != null
            if (!alreadyQueued && !alreadySynced) {
                q.upsertCategoryOutbox(
                    sync_id = mappedSyncId,
                    name = cat.name,
                    sort_order = cat.sortOrder.toLong(),
                    flags = cat.flags.toLong(),
                    deleted = 0L,
                    edited_at = 0L,
                    is_first_sync = 1L,
                )
            }
        }

        val libraryEntries = bridge.snapshotExistingLibraryEntries()
        for (entry in libraryEntries) {
            if (!entry.inLibrary) continue
            val alreadyQueued = q.selectLibraryOutboxEditedAt(entry.sourceId, entry.mangaUrl)
                .executeAsOneOrNull() != null
            val alreadySynced = q.selectLibraryRemoteState(entry.sourceId, entry.mangaUrl)
                .executeAsOneOrNull() != null
            if (!alreadyQueued && !alreadySynced) {
                val syncCatIds = entry.localCategoryIds.mapNotNull { localCatId ->
                    q.selectCategorySyncIdByLocalId(localCatId).executeAsOneOrNull()
                }.distinct()
                q.upsertLibraryOutbox(
                    source_id = entry.sourceId,
                    manga_url = entry.mangaUrl,
                    in_library = 1L,
                    date_added = entry.dateAdded.coerceAtLeast(0L),
                    title = entry.title,
                    author = entry.author,
                    artist = entry.artist,
                    description = entry.description,
                    genres = entry.genres,
                    status = entry.status.toLong(),
                    thumbnail_url = entry.thumbnailUrl,
                    category_ids_json = json.encodeToString(stringListSerializer, syncCatIds),
                    edited_at = 0L,
                    is_first_sync = 1L,
                )
            }
        }
    }

    private suspend fun prepareProgressFirstSync() {
        val snapshots = localBridge.snapshotExistingProgress()
        for (snap in snapshots) {
            val isEmpty = !snap.read && !snap.bookmark &&
                snap.pageNumber <= 0 && snap.offsetFraction <= 0f
            if (isEmpty) continue

            val alreadyQueued = q.selectOutboxEditedAt(
                snap.sourceId,
                snap.mangaUrl,
                snap.chapterUrl,
            ).executeAsOneOrNull() != null
            val alreadySynced = q.selectRemoteState(
                snap.sourceId,
                snap.mangaUrl,
                snap.chapterUrl,
            ).executeAsOneOrNull() != null

            if (!alreadyQueued && !alreadySynced) {
                q.upsertOutbox(
                    source_id = snap.sourceId,
                    manga_url = snap.mangaUrl,
                    chapter_url = snap.chapterUrl,
                    read = if (snap.read) 1L else 0L,
                    bookmark = if (snap.bookmark) 1L else 0L,
                    page_number = snap.pageNumber.coerceAtLeast(0).toLong(),
                    offset_fraction = snap.offsetFraction.coerceIn(0f, 1f).toDouble(),
                    edited_at = 0L,
                    is_first_sync = 1L,
                )
            }
        }
    }

    private suspend fun pushLoop(config: SyncConfig) {
        while (true) {
            coroutineContext.ensureActive()
            val liveConfig = configStore.load()
            if (!liveConfig.isConfigured) break

            var remainingBudget = MAX_PUSH_BATCH
            val catRows = q.selectCategoryOutboxBatch(remainingBudget.toLong()).executeAsList()
            remainingBudget -= catRows.size
            val libRows = if (remainingBudget > 0) {
                q.selectLibraryOutboxBatch(remainingBudget.toLong()).executeAsList()
            } else {
                emptyList()
            }
            remainingBudget -= libRows.size
            val progRows = if (remainingBudget > 0) {
                q.selectOutboxBatch(remainingBudget.toLong()).executeAsList()
            } else {
                emptyList()
            }

            if (catRows.isEmpty() && libRows.isEmpty() && progRows.isEmpty()) break

            val categoryPayloads = catRows.map { row ->
                val remoteState = q.selectCategoryRemoteState(row.sync_id).executeAsOneOrNull()
                CategoryChangePayload(
                    syncId = row.sync_id,
                    name = row.name,
                    sortOrder = row.sort_order.toInt(),
                    flags = row.flags.toInt(),
                    deleted = row.deleted != 0L,
                    baseRevision = remoteState?.revision ?: 0L,
                    editedAt = row.edited_at,
                    isFirstSync = row.is_first_sync != 0L,
                )
            }

            val libraryPayloads = libRows.map { row ->
                val remoteState = q.selectLibraryRemoteState(row.source_id, row.manga_url).executeAsOneOrNull()
                val categoryIds = runCatching {
                    json.decodeFromString(stringListSerializer, row.category_ids_json)
                }.getOrDefault(emptyList())
                LibraryChangePayload(
                    sourceId = row.source_id,
                    mangaUrl = row.manga_url,
                    inLibrary = row.in_library != 0L,
                    dateAdded = row.date_added,
                    title = row.title,
                    author = row.author,
                    artist = row.artist,
                    description = row.description,
                    genres = row.genres,
                    status = row.status.toInt(),
                    thumbnailUrl = row.thumbnail_url,
                    categoryIds = categoryIds,
                    baseRevision = remoteState?.revision ?: 0L,
                    editedAt = row.edited_at,
                    isFirstSync = row.is_first_sync != 0L,
                )
            }

            val progressPayloads = progRows.map { row ->
                val remoteState = q.selectRemoteState(
                    row.source_id,
                    row.manga_url,
                    row.chapter_url,
                ).executeAsOneOrNull()
                ProgressChangePayload(
                    sourceId = row.source_id,
                    mangaUrl = row.manga_url,
                    chapterUrl = row.chapter_url,
                    read = row.read != 0L,
                    bookmark = row.bookmark != 0L,
                    pageNumber = row.page_number.toInt().coerceAtLeast(0),
                    offsetFraction = row.offset_fraction.toFloat().coerceIn(0f, 1f),
                    baseRevision = remoteState?.revision ?: 0L,
                    editedAt = row.edited_at,
                    isFirstSync = row.is_first_sync != 0L,
                )
            }

            val response = try {
                transport.push(
                    serverUrl = config.serverUrl,
                    bearerToken = config.bearerToken,
                    request = PushRequestPayload(
                        clientNow = nowMs(),
                        changes = progressPayloads,
                        libraryChanges = libraryPayloads,
                        categoryChanges = categoryPayloads,
                    ),
                )
            } catch (err: Throwable) {
                catRows.forEach { q.incrementCategoryOutboxRetry(it.sync_id) }
                libRows.forEach { q.incrementLibraryOutboxRetry(it.source_id, it.manga_url) }
                progRows.forEach { q.incrementOutboxRetry(it.source_id, it.manga_url, it.chapter_url) }
                throw err
            }

            // Reconcile category results
            val sentCatEditedAt = catRows.associate { it.sync_id to it.edited_at }
            for (item in response.categoryResults) {
                val pushedAt = sentCatEditedAt[item.syncId] ?: Long.MAX_VALUE
                q.deleteCategoryOutboxIfNotNewer(item.syncId, pushedAt)
                val rec = item.record
                if (rec.revision > 0L) {
                    q.upsertCategoryRemoteState(
                        sync_id = item.syncId,
                        revision = rec.revision,
                        seq = rec.seq,
                        edited_at = rec.editedAt,
                        updated_by = rec.updatedBy,
                    )
                }
                val stillHasNewer = q.selectCategoryOutboxEditedAt(item.syncId).executeAsOneOrNull() != null
                if (!stillHasNewer &&
                    (item.status == "conflict_server_won" || item.status == "ignored_empty") &&
                    rec.revision > 0L
                ) {
                    applyRemoteCategory(
                        RemoteCategoryRecord(
                            syncId = item.syncId,
                            name = rec.name,
                            sortOrder = rec.sortOrder,
                            flags = rec.flags,
                            deleted = rec.deleted,
                            revision = rec.revision,
                            seq = rec.seq,
                            editedAt = rec.editedAt,
                            updatedBy = rec.updatedBy,
                        ),
                    )
                }
            }

            // Reconcile library results
            val sentLibEditedAt = libRows.associate { (it.source_id to it.manga_url) to it.edited_at }
            for (item in response.libraryResults) {
                val pushedAt = sentLibEditedAt[item.sourceId to item.mangaUrl] ?: Long.MAX_VALUE
                q.deleteLibraryOutboxIfNotNewer(item.sourceId, item.mangaUrl, pushedAt)
                val rec = item.record
                if (rec.revision > 0L) {
                    q.upsertLibraryRemoteState(
                        source_id = item.sourceId,
                        manga_url = item.mangaUrl,
                        revision = rec.revision,
                        seq = rec.seq,
                        edited_at = rec.editedAt,
                        updated_by = rec.updatedBy,
                    )
                }
                val stillHasNewer = q.selectLibraryOutboxEditedAt(item.sourceId, item.mangaUrl)
                    .executeAsOneOrNull() != null
                if (!stillHasNewer &&
                    (item.status == "conflict_server_won" || item.status == "ignored_empty") &&
                    rec.revision > 0L
                ) {
                    applyRemoteLibrary(
                        RemoteLibraryEntry(
                            sourceId = item.sourceId,
                            mangaUrl = item.mangaUrl,
                            inLibrary = rec.inLibrary,
                            dateAdded = rec.dateAdded,
                            title = rec.title,
                            author = rec.author,
                            artist = rec.artist,
                            description = rec.description,
                            genres = rec.genres,
                            status = rec.status,
                            thumbnailUrl = rec.thumbnailUrl,
                            categoryIds = rec.categoryIds,
                            revision = rec.revision,
                            seq = rec.seq,
                            editedAt = rec.editedAt,
                            updatedBy = rec.updatedBy,
                        ),
                    )
                }
            }

            // Reconcile progress results
            val sentEditedAtByKey = progRows.associateBy(
                keySelector = { Triple(it.source_id, it.manga_url, it.chapter_url) },
                valueTransform = { it.edited_at },
            )
            for (item in response.results) {
                val key = Triple(item.sourceId, item.mangaUrl, item.chapterUrl)
                val sentEditedAt = sentEditedAtByKey[key] ?: Long.MAX_VALUE

                q.deleteOutboxIfNotNewer(
                    source_id = item.sourceId,
                    manga_url = item.mangaUrl,
                    chapter_url = item.chapterUrl,
                    pushed_edited_at = sentEditedAt,
                )

                val rec = item.record
                if (rec.revision > 0L) {
                    q.upsertRemoteState(
                        source_id = item.sourceId,
                        manga_url = item.mangaUrl,
                        chapter_url = item.chapterUrl,
                        revision = rec.revision,
                        seq = rec.seq,
                        edited_at = rec.editedAt,
                        updated_by = rec.updatedBy,
                    )
                }

                val stillHasNewerOutbox = q.selectOutboxEditedAt(
                    item.sourceId,
                    item.mangaUrl,
                    item.chapterUrl,
                ).executeAsOneOrNull() != null

                if (!stillHasNewerOutbox &&
                    (item.status == "conflict_server_won" || item.status == "ignored_empty") &&
                    rec.revision > 0L
                ) {
                    val remote = RemoteChapterProgress(
                        sourceId = item.sourceId,
                        mangaUrl = item.mangaUrl,
                        chapterUrl = item.chapterUrl,
                        read = rec.read,
                        bookmark = rec.bookmark,
                        pageNumber = rec.pageNumber,
                        offsetFraction = rec.offsetFraction,
                        revision = rec.revision,
                        seq = rec.seq,
                        editedAt = rec.editedAt,
                        updatedBy = rec.updatedBy,
                    )
                    if (!applyRemoteAndSavePosition(remote)) {
                        upsertPending(remote)
                    }
                }
            }

            _status.value = _status.value.copy(
                pendingOutboxCount = countTotalOutbox(),
            )
        }
    }

    private suspend fun pullLoop(config: SyncConfig): List<RemoteLibraryEntry> {
        val meta = q.getSyncMeta().executeAsOne()
        var afterSeq = meta.last_seq
        val pulledLibraryEntries = mutableListOf<RemoteLibraryEntry>()

        while (true) {
            coroutineContext.ensureActive()
            if (!configStore.load().isConfigured) break

            val response = transport.pull(
                serverUrl = config.serverUrl,
                bearerToken = config.bearerToken,
                afterSeq = afterSeq,
                limit = MAX_PULL_LIMIT,
            )

            // Apply categories first so mapped local category IDs exist before applying library entries.
            for (cat in response.categoryChanges) {
                q.upsertCategoryRemoteState(
                    sync_id = cat.syncId,
                    revision = cat.revision,
                    seq = cat.seq,
                    edited_at = cat.editedAt,
                    updated_by = cat.updatedBy,
                )
                val hasUnsentLocal = q.selectCategoryOutboxEditedAt(cat.syncId).executeAsOneOrNull() != null
                if (!hasUnsentLocal) {
                    applyRemoteCategory(
                        RemoteCategoryRecord(
                            syncId = cat.syncId,
                            name = cat.name,
                            sortOrder = cat.sortOrder,
                            flags = cat.flags,
                            deleted = cat.deleted,
                            revision = cat.revision,
                            seq = cat.seq,
                            editedAt = cat.editedAt,
                            updatedBy = cat.updatedBy,
                        ),
                    )
                }
            }

            for (lib in response.libraryChanges) {
                q.upsertLibraryRemoteState(
                    source_id = lib.sourceId,
                    manga_url = lib.mangaUrl,
                    revision = lib.revision,
                    seq = lib.seq,
                    edited_at = lib.editedAt,
                    updated_by = lib.updatedBy,
                )
                val hasUnsentLocal = q.selectLibraryOutboxEditedAt(lib.sourceId, lib.mangaUrl)
                    .executeAsOneOrNull() != null
                if (!hasUnsentLocal) {
                    val entry = RemoteLibraryEntry(
                        sourceId = lib.sourceId,
                        mangaUrl = lib.mangaUrl,
                        inLibrary = lib.inLibrary,
                        dateAdded = lib.dateAdded,
                        title = lib.title,
                        author = lib.author,
                        artist = lib.artist,
                        description = lib.description,
                        genres = lib.genres,
                        status = lib.status,
                        thumbnailUrl = lib.thumbnailUrl,
                        categoryIds = lib.categoryIds,
                        revision = lib.revision,
                        seq = lib.seq,
                        editedAt = lib.editedAt,
                        updatedBy = lib.updatedBy,
                    )
                    applyRemoteLibrary(entry)
                    if (entry.inLibrary) {
                        pulledLibraryEntries += entry
                    }
                }
            }

            for (item in response.changes) {
                q.upsertRemoteState(
                    source_id = item.sourceId,
                    manga_url = item.mangaUrl,
                    chapter_url = item.chapterUrl,
                    revision = item.revision,
                    seq = item.seq,
                    edited_at = item.editedAt,
                    updated_by = item.updatedBy,
                )

                val hasUnsentLocalEdit = q.selectOutboxEditedAt(
                    item.sourceId,
                    item.mangaUrl,
                    item.chapterUrl,
                ).executeAsOneOrNull() != null

                if (!hasUnsentLocalEdit) {
                    val remote = RemoteChapterProgress(
                        sourceId = item.sourceId,
                        mangaUrl = item.mangaUrl,
                        chapterUrl = item.chapterUrl,
                        read = item.read,
                        bookmark = item.bookmark,
                        pageNumber = item.pageNumber,
                        offsetFraction = item.offsetFraction,
                        revision = item.revision,
                        seq = item.seq,
                        editedAt = item.editedAt,
                        updatedBy = item.updatedBy,
                    )
                    if (!applyRemoteAndSavePosition(remote)) {
                        upsertPending(remote)
                    }
                }
            }

            afterSeq = maxOf(afterSeq, response.latestSeq)
            q.updateSyncMetaSeq(last_seq = afterSeq, last_sync_at = nowMs())
            _status.value = _status.value.copy(lastSeq = afterSeq)
            if (!response.hasMore) break
        }
        return pulledLibraryEntries
    }

    private suspend fun applyRemoteCategory(remote: RemoteCategoryRecord) {
        val bridge = localLibraryBridge ?: return
        val existingLocalId = q.selectCategoryLocalIdBySyncId(remote.syncId).executeAsOneOrNull()
        val resultingLocalId = bridge.applyRemoteCategory(remote, existingLocalId)
        if (remote.deleted) {
            q.deleteCategoryMapBySyncId(remote.syncId)
        } else if (resultingLocalId != null) {
            q.upsertCategoryMap(local_id = resultingLocalId, sync_id = remote.syncId, deleted = 0L)
        }
    }

    private suspend fun applyRemoteLibrary(remote: RemoteLibraryEntry) {
        val bridge = localLibraryBridge ?: return
        val localCategoryIds = if (remote.inLibrary) {
            remote.categoryIds.mapNotNull { syncId ->
                q.selectCategoryLocalIdBySyncId(syncId).executeAsOneOrNull()
            }
        } else {
            emptyList()
        }
        bridge.applyRemoteLibraryEntry(remote, localCategoryIds)
    }

    private suspend fun applyRemoteAndSavePosition(remote: RemoteChapterProgress): Boolean {
        val applied = localBridge.applyRemoteProgress(remote)
        if (applied) {
            positionStore.savePosition(
                sourceId = remote.sourceId,
                mangaUrl = remote.mangaUrl,
                chapterUrl = remote.chapterUrl,
                pageNumber = remote.pageNumber,
                offsetFraction = remote.offsetFraction,
                updatedAt = remote.editedAt.takeIf { it > 0L } ?: nowMs(),
            )
        }
        return applied
    }

    private fun upsertPending(remote: RemoteChapterProgress) {
        q.upsertPendingProgress(
            source_id = remote.sourceId,
            manga_url = remote.mangaUrl,
            chapter_url = remote.chapterUrl,
            read = if (remote.read) 1L else 0L,
            bookmark = if (remote.bookmark) 1L else 0L,
            page_number = remote.pageNumber.coerceAtLeast(0).toLong(),
            offset_fraction = remote.offsetFraction.coerceIn(0f, 1f).toDouble(),
            revision = remote.revision,
            seq = remote.seq,
            edited_at = remote.editedAt,
            updated_by = remote.updatedBy,
        )
    }

    companion object {
        const val MAX_PUSH_BATCH = 25
        const val MAX_PULL_LIMIT = 100
    }
}

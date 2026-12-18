package yokai.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SyncEngine(
    private val positionStore: ChapterPositionStore,
    private val configStore: SyncConfigStore,
    private val transport: SyncTransport,
    private val localBridge: SyncLocalChapterBridge,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val q = positionStore.db.syncQueries
    private val syncMutex = Mutex()

    private val _status = MutableStateFlow(SyncStatusSnapshot())
    val status: StateFlow<SyncStatusSnapshot> = _status.asStateFlow()

    suspend fun refreshStatusSnapshot() = withContext(Dispatchers.IO) {
        q.ensureSyncMeta()
        val meta = q.getSyncMeta().executeAsOne()
        val outboxCount = q.countOutbox().executeAsOne()
        _status.value = _status.value.copy(
            pendingOutboxCount = outboxCount,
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
        _status.value = _status.value.copy(
            pendingOutboxCount = q.countOutbox().executeAsOne(),
        )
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

                if (meta.first_sync_completed == 0L) {
                    // Pull first so any existing timestamped server progress populates sync_remote_state
                    // and applies before we enqueue pre-sync non-empty chapters.
                    pullLoop(config)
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
                    q.markFirstSyncCompleted()
                }

                pushLoop(config)
                pullLoop(config)
            }
        }

        return@withLock withContext(Dispatchers.IO) {
            q.ensureSyncMeta()
            val meta = q.getSyncMeta().executeAsOne()
            val pendingCount = q.countOutbox().executeAsOne()
            val updatedSnapshot = SyncStatusSnapshot(
                pendingOutboxCount = pendingCount,
                lastSyncAt = meta.last_sync_at,
                lastSeq = meta.last_seq,
                isSyncing = false,
                lastError = result.exceptionOrNull()?.let { it.message ?: it::class.java.simpleName },
            )
            _status.value = updatedSnapshot
            result.map { updatedSnapshot }
        }
    }

    private suspend fun pushLoop(config: SyncConfig) {
        while (true) {
            val batch = q.selectOutboxBatch(MAX_PUSH_BATCH.toLong()).executeAsList()
            if (batch.isEmpty()) break

            val payloads = batch.map { row ->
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
                        changes = payloads,
                    ),
                )
            } catch (err: Throwable) {
                for (row in batch) {
                    q.incrementOutboxRetry(row.source_id, row.manga_url, row.chapter_url)
                }
                throw err
            }

            val sentEditedAtByKey = batch.associateBy(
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

                // If server kept a winning/existing record during conflict or empty first sync,
                // apply it locally unless the user made an even newer offline edit while pushing.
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
        }
    }

    private suspend fun pullLoop(config: SyncConfig) {
        var meta = q.getSyncMeta().executeAsOne()
        var afterSeq = meta.last_seq

        while (true) {
            val response = transport.pull(
                serverUrl = config.serverUrl,
                bearerToken = config.bearerToken,
                afterSeq = afterSeq,
                limit = MAX_PULL_LIMIT,
            )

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
            if (!response.hasMore) break
        }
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
        const val MAX_PUSH_BATCH = 10
        const val MAX_PULL_LIMIT = 50
    }
}

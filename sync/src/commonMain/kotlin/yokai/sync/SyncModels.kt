package yokai.sync

import kotlinx.serialization.Serializable

@Serializable
data class SyncConfig(
    val serverUrl: String = "",
    val bearerToken: String = "",
    val enabled: Boolean = false,
) {
    val isConfigured: Boolean
        get() = enabled && serverUrl.isNotBlank() && bearerToken.isNotBlank()
}

@Serializable
data class ProgressChangePayload(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val read: Boolean,
    val bookmark: Boolean,
    val pageNumber: Int,
    val offsetFraction: Float,
    val baseRevision: Long,
    val editedAt: Long,
    val isFirstSync: Boolean = false,
)

@Serializable
data class PushRequestPayload(
    val clientNow: Long,
    val changes: List<ProgressChangePayload>,
)

@Serializable
data class SyncedProgressRecord(
    val read: Boolean,
    val bookmark: Boolean,
    val pageNumber: Int,
    val offsetFraction: Float,
    val revision: Long,
    val seq: Long,
    val editedAt: Long,
    val updatedBy: String,
)

@Serializable
data class PushItemResult(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val status: String,
    val record: SyncedProgressRecord,
)

@Serializable
data class PushResponsePayload(
    val serverNow: Long,
    val results: List<PushItemResult>,
)

@Serializable
data class PulledProgressItem(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val read: Boolean,
    val bookmark: Boolean,
    val pageNumber: Int,
    val offsetFraction: Float,
    val revision: Long,
    val seq: Long,
    val editedAt: Long,
    val updatedBy: String,
)

@Serializable
data class PullResponsePayload(
    val serverNow: Long,
    val latestSeq: Long,
    val hasMore: Boolean,
    val changes: List<PulledProgressItem>,
)

data class ChapterProgressSnapshot(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val read: Boolean,
    val bookmark: Boolean,
    val pageNumber: Int,
    val offsetFraction: Float,
)

data class RemoteChapterProgress(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val read: Boolean,
    val bookmark: Boolean,
    val pageNumber: Int,
    val offsetFraction: Float,
    val revision: Long,
    val seq: Long,
    val editedAt: Long,
    val updatedBy: String,
)

data class SyncStatusSnapshot(
    val pendingOutboxCount: Long = 0L,
    val lastSyncAt: Long = 0L,
    val lastSeq: Long = 0L,
    val isSyncing: Boolean = false,
    val lastError: String? = null,
)

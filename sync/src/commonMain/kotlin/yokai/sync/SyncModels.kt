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
data class LibraryChangePayload(
    val sourceId: Long,
    val mangaUrl: String,
    val inLibrary: Boolean,
    val dateAdded: Long,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: String? = null,
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val categoryIds: List<String> = emptyList(),
    val baseRevision: Long,
    val editedAt: Long,
    val isFirstSync: Boolean = false,
)

@Serializable
data class CategoryChangePayload(
    val syncId: String,
    val name: String,
    val sortOrder: Int,
    val flags: Int,
    val deleted: Boolean,
    val baseRevision: Long,
    val editedAt: Long,
    val isFirstSync: Boolean = false,
)

@Serializable
data class PushRequestPayload(
    val clientNow: Long,
    val changes: List<ProgressChangePayload> = emptyList(),
    val libraryChanges: List<LibraryChangePayload> = emptyList(),
    val categoryChanges: List<CategoryChangePayload> = emptyList(),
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
data class SyncedLibraryRecord(
    val inLibrary: Boolean,
    val dateAdded: Long,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: String? = null,
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val categoryIds: List<String> = emptyList(),
    val revision: Long,
    val seq: Long,
    val editedAt: Long,
    val updatedBy: String,
)

@Serializable
data class LibraryItemResult(
    val sourceId: Long,
    val mangaUrl: String,
    val status: String,
    val record: SyncedLibraryRecord,
)

@Serializable
data class SyncedCategoryRecord(
    val name: String,
    val sortOrder: Int,
    val flags: Int,
    val deleted: Boolean,
    val revision: Long,
    val seq: Long,
    val editedAt: Long,
    val updatedBy: String,
)

@Serializable
data class CategoryItemResult(
    val syncId: String,
    val status: String,
    val record: SyncedCategoryRecord,
)

@Serializable
data class PushResponsePayload(
    val serverNow: Long,
    val results: List<PushItemResult> = emptyList(),
    val libraryResults: List<LibraryItemResult> = emptyList(),
    val categoryResults: List<CategoryItemResult> = emptyList(),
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
data class PulledLibraryItem(
    val sourceId: Long,
    val mangaUrl: String,
    val inLibrary: Boolean,
    val dateAdded: Long,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: String? = null,
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val categoryIds: List<String> = emptyList(),
    val revision: Long,
    val seq: Long,
    val editedAt: Long,
    val updatedBy: String,
)

@Serializable
data class PulledCategoryItem(
    val syncId: String,
    val name: String,
    val sortOrder: Int,
    val flags: Int,
    val deleted: Boolean,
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
    val changes: List<PulledProgressItem> = emptyList(),
    val libraryChanges: List<PulledLibraryItem> = emptyList(),
    val categoryChanges: List<PulledCategoryItem> = emptyList(),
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

data class LocalCategorySnapshot(
    val localId: Long,
    val name: String,
    val sortOrder: Int,
    val flags: Int,
)

data class LocalLibrarySnapshot(
    val sourceId: Long,
    val mangaUrl: String,
    val inLibrary: Boolean,
    val dateAdded: Long,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: String? = null,
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val localCategoryIds: List<Long> = emptyList(),
)

data class RemoteCategoryRecord(
    val syncId: String,
    val name: String,
    val sortOrder: Int,
    val flags: Int,
    val deleted: Boolean,
    val revision: Long,
    val seq: Long,
    val editedAt: Long,
    val updatedBy: String,
)

data class RemoteLibraryEntry(
    val sourceId: Long,
    val mangaUrl: String,
    val inLibrary: Boolean,
    val dateAdded: Long,
    val title: String,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: String? = null,
    val status: Int = 0,
    val thumbnailUrl: String? = null,
    val categoryIds: List<String> = emptyList(),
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

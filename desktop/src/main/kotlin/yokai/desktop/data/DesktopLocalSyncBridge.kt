package yokai.desktop.data

import yokai.sync.ChapterPositionStore
import yokai.sync.ChapterProgressSnapshot
import yokai.sync.LocalCategorySnapshot
import yokai.sync.LocalLibrarySnapshot
import yokai.sync.RemoteCategoryRecord
import yokai.sync.RemoteChapterProgress
import yokai.sync.RemoteLibraryEntry
import yokai.sync.SyncLocalChapterBridge
import yokai.sync.SyncLocalLibraryBridge

class DesktopLocalSyncBridge(
    private val repository: DesktopRepository,
    private val positionStore: ChapterPositionStore,
    private val onRemoteLibrarySyncedCallback: suspend (List<RemoteLibraryEntry>) -> Unit = {},
) : SyncLocalChapterBridge, SyncLocalLibraryBridge {
    override suspend fun snapshotExistingProgress(): List<ChapterProgressSnapshot> =
        repository.snapshotAllChaptersForSync(positionStore)

    override suspend fun applyRemoteProgress(progress: RemoteChapterProgress): Boolean =
        repository.applyRemoteChapterProgress(progress)

    override suspend fun snapshotExistingCategories(): List<LocalCategorySnapshot> =
        repository.snapshotCategoriesForSync()

    override suspend fun snapshotExistingLibraryEntries(): List<LocalLibrarySnapshot> =
        repository.snapshotLibraryEntriesForSync()

    override suspend fun applyRemoteCategory(
        category: RemoteCategoryRecord,
        existingLocalId: Long?,
    ): Long? = repository.applyRemoteCategory(category, existingLocalId)

    override suspend fun applyRemoteLibraryEntry(
        entry: RemoteLibraryEntry,
        mappedLocalCategoryIds: List<Long>,
    ) = repository.applyRemoteLibraryEntry(entry, mappedLocalCategoryIds)

    override suspend fun onRemoteLibrarySynced(entries: List<RemoteLibraryEntry>) {
        onRemoteLibrarySyncedCallback(entries)
    }
}

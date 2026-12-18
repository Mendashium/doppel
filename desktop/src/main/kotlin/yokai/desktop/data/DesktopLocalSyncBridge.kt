package yokai.desktop.data

import yokai.sync.ChapterPositionStore
import yokai.sync.ChapterProgressSnapshot
import yokai.sync.RemoteChapterProgress
import yokai.sync.SyncLocalChapterBridge

class DesktopLocalSyncBridge(
    private val repository: DesktopRepository,
    private val positionStore: ChapterPositionStore,
) : SyncLocalChapterBridge {
    override suspend fun snapshotExistingProgress(): List<ChapterProgressSnapshot> =
        repository.snapshotAllChaptersForSync(positionStore)

    override suspend fun applyRemoteProgress(progress: RemoteChapterProgress): Boolean =
        repository.applyRemoteChapterProgress(progress)
}

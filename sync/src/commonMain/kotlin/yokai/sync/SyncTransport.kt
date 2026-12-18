package yokai.sync

interface SyncTransport {
    suspend fun push(
        serverUrl: String,
        bearerToken: String,
        request: PushRequestPayload,
    ): PushResponsePayload

    suspend fun pull(
        serverUrl: String,
        bearerToken: String,
        afterSeq: Long,
        limit: Int,
    ): PullResponsePayload
}

interface SyncLocalChapterBridge {
    /**
     * Collects existing local chapter progress before first sync.
     * Pre-sync rows are tagged `isFirstSync = true, editedAt = 0` so empty rows never
     * erase real progress on the server.
     */
    suspend fun snapshotExistingProgress(): List<ChapterProgressSnapshot>

    /**
     * Applies remote state to the local chapter store.
     * Returns `true` if the chapter exists locally (and was updated), or `false` if this device
     * hasn't added that manga/chapter yet so the engine caches it in `pending_remote_progress`.
     */
    suspend fun applyRemoteProgress(progress: RemoteChapterProgress): Boolean
}

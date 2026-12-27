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

interface SyncLocalLibraryBridge {
    /** Collects existing local categories for pre-sync ID derivation and upload. */
    suspend fun snapshotExistingCategories(): List<LocalCategorySnapshot>

    /** Collects existing favorited manga and their assigned local category IDs. */
    suspend fun snapshotExistingLibraryEntries(): List<LocalLibrarySnapshot>

    /**
     * Creates, updates, renames, or deletes a local category matching [category].
     * When [existingLocalId] is null and `!category.deleted`, implementations should also check
     * for an unmapped pre-sync category with matching normalized name so first sync merges cleanly.
     * Returns the local category row ID (or null if deleted).
     */
    suspend fun applyRemoteCategory(
        category: RemoteCategoryRecord,
        existingLocalId: Long?,
    ): Long?

    /**
     * Applies an incoming library entry (addition, metadata update, removal marker `inLibrary = false`,
     * and assigned [mappedLocalCategoryIds]).
     */
    suspend fun applyRemoteLibraryEntry(
        entry: RemoteLibraryEntry,
        mappedLocalCategoryIds: List<Long>,
    )

    /**
     * Invoked after a pull pass with incoming active library entries so the host app
     * can lazily hydrate manga details/chapters from installed extensions.
     */
    suspend fun onRemoteLibrarySynced(entries: List<RemoteLibraryEntry>) {}
}

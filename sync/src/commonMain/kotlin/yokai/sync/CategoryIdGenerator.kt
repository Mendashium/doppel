package yokai.sync

expect object CategoryIdGenerator {
    /**
     * Derives a deterministic permanent category ID for categories that already existed
     * before first sync from their trimmed, lowercased name so both devices agree.
     */
    fun deriveLegacySyncId(name: String): String

    /** Generates a new random permanent ID for categories created after first sync. */
    fun newRandomSyncId(): String
}

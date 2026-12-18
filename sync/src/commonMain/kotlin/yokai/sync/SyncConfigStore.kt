package yokai.sync

expect class SyncConfigStore {
    fun load(): SyncConfig
    fun save(config: SyncConfig)
    fun clear()
}

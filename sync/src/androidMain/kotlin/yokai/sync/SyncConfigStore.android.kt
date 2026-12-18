package yokai.sync

import android.content.Context

actual class SyncConfigStore(
    context: Context,
) {
    private val prefs = context.getSharedPreferences("yokai_sync_private", Context.MODE_PRIVATE)

    actual fun load(): SyncConfig = SyncConfig(
        serverUrl = prefs.getString(KEY_SERVER_URL, "").orEmpty(),
        bearerToken = prefs.getString(KEY_BEARER_TOKEN, "").orEmpty(),
        enabled = prefs.getBoolean(KEY_ENABLED, false),
    )

    actual fun save(config: SyncConfig) {
        prefs.edit()
            .putString(KEY_SERVER_URL, config.serverUrl.trim())
            .putString(KEY_BEARER_TOKEN, config.bearerToken.trim())
            .putBoolean(KEY_ENABLED, config.enabled)
            .apply()
    }

    actual fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val KEY_SERVER_URL = "server_url"
        const val KEY_BEARER_TOKEN = "bearer_token"
        const val KEY_ENABLED = "enabled"
    }
}

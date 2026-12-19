package yokai.sync

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.json.Json

actual class SyncConfigStore(
    private val configFile: Path = defaultDesktopConfigFile(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    actual fun load(): SyncConfig {
        if (!configFile.exists()) return SyncConfig()
        return runCatching {
            json.decodeFromString(SyncConfig.serializer(), configFile.readText())
        }.getOrDefault(SyncConfig())
    }

    actual fun save(config: SyncConfig) {
        configFile.parent?.let { Files.createDirectories(it) }
        configFile.writeText(json.encodeToString(SyncConfig.serializer(), config))
    }

    actual fun clear() {
        runCatching { Files.deleteIfExists(configFile) }
    }

    companion object {
        fun defaultDesktopConfigFile(): Path {
            val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            val doppelFile = if (appData != null) {
                Path.of(appData, "Doppel", "sync-config.json")
            } else {
                Path.of(System.getProperty("user.home"), ".config", "doppel", "sync-config.json")
            }
            val legacyFile = if (appData != null) {
                Path.of(appData, "YokaiWin", "sync-config.json")
            } else {
                Path.of(System.getProperty("user.home"), ".config", "yokai-win", "sync-config.json")
            }
            return if (!doppelFile.exists() && legacyFile.exists()) legacyFile else doppelFile
        }
    }
}

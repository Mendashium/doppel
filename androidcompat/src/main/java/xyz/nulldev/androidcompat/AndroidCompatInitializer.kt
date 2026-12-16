package xyz.nulldev.androidcompat

import xyz.nulldev.androidcompat.config.CompatConfig
import java.net.CookieHandler
import java.net.CookieManager
import java.nio.file.Path

/**
 * Initializes the Android compatibility module
 */
class AndroidCompatInitializer(
    private val rootDir: Path? = null,
) {
    fun init() {
        if (rootDir != null) {
            CompatConfig.setRootDir(rootDir.toAbsolutePath().toString())
        }

        if (CookieHandler.getDefault() !is CookieManager) {
            CookieHandler.setDefault(CookieManager())
        }

        // Set some properties extensions use
        System.setProperty(
            "http.agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36",
        )
    }
}

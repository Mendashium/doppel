package eu.kanade.tachiyomi

/**
 * Used by Tachiyomi/Mihon/Keiyoushi extensions (mirrors app/src/main/java/eu/kanade/tachiyomi/AppInfo.kt).
 */
object AppInfo {
    fun getVersionCode(): Int = 162

    fun getVersionName(): String = "1.10.3"

    fun getSupportedImageMimeTypes(): List<String> = listOf(
        "image/jpeg",
        "image/png",
        "image/webp",
        "image/gif",
        "image/avif",
        "image/jxl",
    )
}

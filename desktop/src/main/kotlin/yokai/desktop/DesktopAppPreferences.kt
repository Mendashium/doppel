package yokai.desktop

import eu.kanade.tachiyomi.core.preference.Preference
import eu.kanade.tachiyomi.core.preference.PreferenceStore
import eu.kanade.tachiyomi.core.preference.getEnum

enum class DesktopStartupTab(val label: String) {
    LIBRARY("Library"),
    SOURCES("Sources"),
    EXTENSIONS("Extensions"),
    DOWNLOADS("Downloads"),
}

enum class DesktopThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
}

enum class DesktopLibrarySort(val label: String) {
    TITLE("Alphabetically"),
    UNREAD_COUNT("Unread Count"),
    DATE_ADDED("Date Added"),
}

/**
 * Persistent desktop application settings modeled after Yokai Android's settings hierarchy.
 */
class DesktopAppPreferences(
    preferences: PreferenceStore,
) {
    // General
    val startupTab: Preference<DesktopStartupTab> =
        preferences.getEnum("desktop_startup_tab", DesktopStartupTab.LIBRARY)

    val confirmExit: Preference<Boolean> =
        preferences.getBoolean("desktop_confirm_exit", false)

    // Appearance
    val themeMode: Preference<DesktopThemeMode> =
        preferences.getEnum("desktop_theme_mode", DesktopThemeMode.DARK)

    val compactLibraryCards: Preference<Boolean> =
        preferences.getBoolean("desktop_compact_library_cards", false)

    // Library
    val librarySort: Preference<DesktopLibrarySort> =
        preferences.getEnum("desktop_library_sort", DesktopLibrarySort.TITLE)

    val librarySortAscending: Preference<Boolean> =
        preferences.getBoolean("desktop_library_sort_ascending", true)

    val downloadedOnly: Preference<Boolean> =
        preferences.getBoolean("desktop_downloaded_only", false)

    val showUnreadBadge: Preference<Boolean> =
        preferences.getBoolean("desktop_show_unread_badge", true)

    val showDownloadedBadge: Preference<Boolean> =
        preferences.getBoolean("desktop_show_downloaded_badge", true)

    val updateLibraryOnStartup: Preference<Boolean> =
        preferences.getBoolean("desktop_update_library_on_startup", false)

    // Downloads (strictly local-only; never synced)
    val customDownloadDir: Preference<String> =
        preferences.getString("desktop_custom_download_dir", "")

    val downloadConcurrency: Preference<Int> =
        preferences.getInt("desktop_download_concurrency", DEFAULT_DOWNLOAD_CONCURRENCY)

    val removeAfterRead: Preference<Boolean> =
        preferences.getBoolean("desktop_remove_after_read", false)

    val removeAfterMarkedAsRead: Preference<Boolean> =
        preferences.getBoolean("desktop_remove_after_marked_as_read", false)

    // Browse & Extensions
    val showNsfwSources: Preference<Boolean> =
        preferences.getBoolean("desktop_show_nsfw_sources", true)

    companion object {
        const val MIN_DOWNLOAD_CONCURRENCY = 1
        const val DEFAULT_DOWNLOAD_CONCURRENCY = 2
        const val MAX_DOWNLOAD_CONCURRENCY = 3
    }
}

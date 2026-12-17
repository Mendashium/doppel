package yokai.desktop

import eu.kanade.tachiyomi.core.preference.Preference
import eu.kanade.tachiyomi.core.preference.PreferenceStore
import eu.kanade.tachiyomi.core.preference.getEnum

enum class DesktopReaderMode(val label: String) {
    SINGLE_PAGE("Single Page"),
    LONG_STRIP("Long Strip"),
}

enum class DesktopReaderBackground(
    val label: String,
    val colorHex: Long,
    val isLight: Boolean,
) {
    DARK("Dark", 0xFF121212, false),
    BLACK("Black", 0xFF000000, false),
    WHITE("White", 0xFFFAFAFA, true),
}

/**
 * Persistent reader preferences for the desktop app backed by SharedPreferences.
 */
class DesktopReaderPreferences(
    private val preferences: PreferenceStore,
) {
    val readerMode: Preference<DesktopReaderMode> =
        preferences.getEnum("desktop_reader_mode", DesktopReaderMode.LONG_STRIP)

    /** Max readable width in dp for Long Strip pages (0 means unlimited / full window width). */
    val longStripMaxWidthDp: Preference<Int> =
        preferences.getInt("desktop_long_strip_max_width_dp", DEFAULT_STRIP_MAX_WIDTH_DP)

    val readerBackground: Preference<DesktopReaderBackground> =
        preferences.getEnum("desktop_reader_background", DesktopReaderBackground.DARK)

    companion object {
        const val MIN_STRIP_MAX_WIDTH_DP = 440
        const val MAX_STRIP_MAX_WIDTH_DP = 1400
        const val DEFAULT_STRIP_MAX_WIDTH_DP = 820
        const val UNLIMITED_STRIP_WIDTH_DP = 0
    }
}

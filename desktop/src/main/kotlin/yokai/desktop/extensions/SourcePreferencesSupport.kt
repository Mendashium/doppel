package yokai.desktop.extensions

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import androidx.preference.TwoStatePreference
import eu.kanade.tachiyomi.source.ConfigurableSource

sealed interface SourcePrefUiItem {
    val preference: Preference
    val key: String?
    val title: String
    val summary: String?
    val enabled: Boolean

    data class Switch(
        override val preference: TwoStatePreference,
        override val key: String?,
        override val title: String,
        override val summary: String?,
        override val enabled: Boolean,
        val checked: Boolean,
    ) : SourcePrefUiItem

    data class SingleList(
        override val preference: ListPreference,
        override val key: String?,
        override val title: String,
        override val summary: String?,
        override val enabled: Boolean,
        val entries: List<Pair<String, String>>, // (label, value)
        val selectedValue: String?,
    ) : SourcePrefUiItem

    data class MultiList(
        override val preference: MultiSelectListPreference,
        override val key: String?,
        override val title: String,
        override val summary: String?,
        override val enabled: Boolean,
        val entries: List<Pair<String, String>>,
        val selectedValues: Set<String>,
    ) : SourcePrefUiItem

    data class TextInput(
        override val preference: EditTextPreference,
        override val key: String?,
        override val title: String,
        override val summary: String?,
        override val enabled: Boolean,
        val value: String,
    ) : SourcePrefUiItem

    data class Info(
        override val preference: Preference,
        override val key: String?,
        override val title: String,
        override val summary: String?,
        override val enabled: Boolean,
    ) : SourcePrefUiItem
}

object SourcePreferencesSupport {
    fun buildItems(
        context: Context,
        source: ConfigurableSource,
    ): Pair<PreferenceScreen, List<SourcePrefUiItem>> {
        val prefs: SharedPreferences = context.getSharedPreferences(
            "source_${source.id}",
            Context.MODE_PRIVATE,
        )
        val screen = PreferenceScreen(context).apply {
            setSharedPreferences(prefs)
        }
        source.setupPreferenceScreen(screen)
        return screen to readItems(screen, prefs)
    }

    fun readItems(screen: PreferenceScreen, prefs: SharedPreferences = screen.sharedPreferences): List<SourcePrefUiItem> {
        return screen.preferences
            .filter { it.visible }
            .map { pref ->
                val title = pref.title?.toString().orEmpty().ifBlank { pref.key ?: "Setting" }
                val summary = pref.summary?.toString()
                when (pref) {
                    is TwoStatePreference -> {
                        val defaultBool = (pref.defaultValue as? Boolean) ?: false
                        val current = if (pref.key != null) {
                            prefs.getBoolean(pref.key, defaultBool)
                        } else {
                            defaultBool
                        }
                        SourcePrefUiItem.Switch(
                            preference = pref,
                            key = pref.key,
                            title = title,
                            summary = summary,
                            enabled = pref.isEnabled,
                            checked = current,
                        )
                    }
                    is ListPreference -> {
                        val entries = pref.entries?.map { it.toString() }.orEmpty()
                        val values = pref.entryValues?.map { it.toString() }.orEmpty()
                        val pairs = entries.zip(values)
                        val defaultStr = pref.defaultValue as? String
                        val current = if (pref.key != null) {
                            prefs.getString(pref.key, defaultStr)
                        } else {
                            defaultStr
                        }
                        SourcePrefUiItem.SingleList(
                            preference = pref,
                            key = pref.key,
                            title = title,
                            summary = summary,
                            enabled = pref.isEnabled,
                            entries = pairs,
                            selectedValue = current,
                        )
                    }
                    is MultiSelectListPreference -> {
                        val entries = pref.entries?.map { it.toString() }.orEmpty()
                        val values = pref.entryValues?.map { it.toString() }.orEmpty()
                        val pairs = entries.zip(values)
                        @Suppress("UNCHECKED_CAST")
                        val defaultSet = (pref.defaultValue as? Set<*>)
                            ?.mapNotNull { it?.toString() }
                            ?.toSet()
                            ?: emptySet()
                        val current = if (pref.key != null) {
                            prefs.getStringSet(pref.key, defaultSet) ?: defaultSet
                        } else {
                            defaultSet
                        }
                        SourcePrefUiItem.MultiList(
                            preference = pref,
                            key = pref.key,
                            title = title,
                            summary = summary,
                            enabled = pref.isEnabled,
                            entries = pairs,
                            selectedValues = current.toSet(),
                        )
                    }
                    is EditTextPreference -> {
                        val defaultStr = (pref.defaultValue as? String) ?: pref.text.orEmpty()
                        val current = if (pref.key != null) {
                            prefs.getString(pref.key, defaultStr).orEmpty()
                        } else {
                            defaultStr
                        }
                        SourcePrefUiItem.TextInput(
                            preference = pref,
                            key = pref.key,
                            title = title,
                            summary = summary,
                            enabled = pref.isEnabled,
                            value = current,
                        )
                    }
                    else -> SourcePrefUiItem.Info(
                        preference = pref,
                        key = pref.key,
                        title = title,
                        summary = summary,
                        enabled = pref.isEnabled,
                    )
                }
            }
    }

    fun updatePreference(pref: Preference, newValue: Any): Boolean {
        val accepted = pref.callChangeListener(newValue)
        if (accepted) {
            runCatching { pref.saveNewValue(newValue) }
        }
        return accepted
    }
}

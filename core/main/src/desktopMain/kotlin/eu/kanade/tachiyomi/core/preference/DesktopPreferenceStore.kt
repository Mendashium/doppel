package eu.kanade.tachiyomi.core.preference

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

class DesktopPreferenceStore(
    private val sharedPreferences: SharedPreferences,
) : PreferenceStore {

    private val keyFlow = MutableSharedFlow<String?>(extraBufferCapacity = 64)

    override fun getString(key: String, defaultValue: String): Preference<String> =
        DesktopPref(key, defaultValue, { sharedPreferences.getString(key, defaultValue) ?: defaultValue }) {
            putString(key, it)
        }

    override fun getLong(key: String, defaultValue: Long): Preference<Long> =
        DesktopPref(key, defaultValue, { sharedPreferences.getLong(key, defaultValue) }) {
            putLong(key, it)
        }

    override fun getInt(key: String, defaultValue: Int): Preference<Int> =
        DesktopPref(key, defaultValue, { sharedPreferences.getInt(key, defaultValue) }) {
            putInt(key, it)
        }

    override fun getFloat(key: String, defaultValue: Float): Preference<Float> =
        DesktopPref(key, defaultValue, { sharedPreferences.getFloat(key, defaultValue) }) {
            putFloat(key, it)
        }

    override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> =
        DesktopPref(key, defaultValue, { sharedPreferences.getBoolean(key, defaultValue) }) {
            putBoolean(key, it)
        }

    override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
        DesktopPref(key, defaultValue, { sharedPreferences.getStringSet(key, defaultValue) ?: defaultValue }) {
            putStringSet(key, it.toMutableSet())
        }

    override fun <T> getObject(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T,
    ): Preference<T> = DesktopPref(
        key,
        defaultValue,
        { sharedPreferences.getString(key, null)?.let(deserializer) ?: defaultValue },
        { putString(key, serializer(it)) },
    )

    override fun getAll(): Map<String, *> = sharedPreferences.all

    private inner class DesktopPref<T>(
        private val key: String,
        private val defaultValue: T,
        private val reader: () -> T,
        private val writer: SharedPreferences.Editor.(T) -> Unit,
    ) : Preference<T> {
        override fun key(): String = key

        override fun get(): T = reader()

        override fun set(value: T) {
            sharedPreferences.edit().apply { writer(value) }.commit()
            keyFlow.tryEmit(key)
        }

        override fun isSet(): Boolean = sharedPreferences.contains(key)

        override fun delete() {
            sharedPreferences.edit().remove(key).commit()
            keyFlow.tryEmit(key)
        }

        override fun defaultValue(): T = defaultValue

        override fun changes(): Flow<T> = keyFlow
            .filter { it == key || it == null }
            .onStart { emit("ignition") }
            .map { get() }
            .conflate()

        override fun stateIn(scope: CoroutineScope): StateFlow<T> =
            changes().stateIn(scope, SharingStarted.Eagerly, get())
    }
}

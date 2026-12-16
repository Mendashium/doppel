package eu.kanade.tachiyomi.network

import android.content.Context
import app.cash.quickjs.QuickJs
import eu.kanade.tachiyomi.util.system.withIOContext

/**
 * Util for evaluating JavaScript in sources.
 */
class JavaScriptEngine(
    @Suppress("UNUSED_PARAMETER") context: Context,
) {

    @Suppress("UNUSED", "UNCHECKED_CAST")
    suspend fun <T> evaluate(script: String): T = withIOContext {
        QuickJs.create().use {
            it.evaluate(script) as T
        }
    }
}

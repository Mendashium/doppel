package yokai.sync

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import yokai.sync.db.SyncDatabase

actual class SyncDriverFactory(
    private val context: Context,
    private val dbName: String = "yokai-sync.db",
) {
    actual fun createDriver(): SqlDriver =
        AndroidSqliteDriver(SyncDatabase.Schema, context, dbName)
}

package yokai.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.nio.file.Path
import yokai.sync.db.SyncDatabase

actual class SyncDriverFactory(
    private val dbPath: Path,
) {
    actual fun createDriver(): SqlDriver = JdbcSqliteDriver("jdbc:sqlite:${dbPath.toAbsolutePath()}").apply {
        execute(null, "PRAGMA busy_timeout=5000;", 0)
        val schemaVersion = SyncDatabase.Schema.version
        val currentVersion = runCatching {
            executeQuery(
                null,
                "PRAGMA user_version;",
                { cursor ->
                    if (cursor.next().value) {
                        QueryResult.Value(cursor.getLong(0) ?: 0L)
                    } else {
                        QueryResult.Value(0L)
                    }
                },
                0,
            ).value
        }.getOrDefault(0L)

        if (currentVersion == 0L) {
            val hasStage2bTable = runCatching {
                executeQuery(
                    null,
                    "SELECT name FROM sqlite_master WHERE type='table' AND name='chapter_position';",
                    { cursor -> QueryResult.Value(cursor.next().value) },
                    0,
                ).value
            }.getOrDefault(false)

            if (!hasStage2bTable) {
                SyncDatabase.Schema.create(this)
            } else if (schemaVersion > 1L) {
                SyncDatabase.Schema.migrate(this, 1L, schemaVersion)
            }
            execute(null, "PRAGMA user_version=$schemaVersion;", 0)
        } else if (currentVersion < schemaVersion) {
            SyncDatabase.Schema.migrate(this, currentVersion, schemaVersion)
            execute(null, "PRAGMA user_version=$schemaVersion;", 0)
        }
    }
}

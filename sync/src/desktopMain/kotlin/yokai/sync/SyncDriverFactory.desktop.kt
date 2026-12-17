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
        val hasTable = runCatching {
            executeQuery(
                null,
                "SELECT name FROM sqlite_master WHERE type='table' AND name='chapter_position';",
                { cursor -> QueryResult.Value(cursor.next().value) },
                0,
            ).value
        }.getOrDefault(false)
        if (!hasTable) {
            SyncDatabase.Schema.create(this)
        }
    }
}

package yokai.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.div

/**
 * Resolves writable storage paths on Windows.
 * Uses `build/stage2-data` on D: during Gradle development, and `%LOCALAPPDATA%\YokaiWin` when packaged.
 */
data class DesktopPaths(
    val rootDir: Path,
    val androidCompatRoot: Path,
    val jcefDir: Path,
    val jcefCacheDir: Path,
    val imageCacheDir: Path,
    val downloadsDir: Path,
    val databaseFile: Path,
    val syncDatabaseFile: Path,
) {
    fun ensureCreated() {
        Files.createDirectories(rootDir)
        Files.createDirectories(androidCompatRoot)
        Files.createDirectories(jcefDir)
        Files.createDirectories(jcefCacheDir)
        Files.createDirectories(imageCacheDir)
        Files.createDirectories(downloadsDir)
        databaseFile.parent?.let { Files.createDirectories(it) }
    }

    companion object {
        fun resolve(): DesktopPaths {
            val override = System.getProperty("yokai.dataDir")?.takeIf { it.isNotBlank() }
            val devBuildDir = Paths.get("build").takeIf {
                Files.isDirectory(it) && (Files.exists(Paths.get("build.gradle.kts")) || Files.exists(Paths.get("desktop", "build.gradle.kts")))
            }
            val root = when {
                override != null -> Paths.get(override).toAbsolutePath()
                devBuildDir != null -> Paths.get("build", "stage2-data").toAbsolutePath()
                else -> {
                    val localAppData = System.getenv("LOCALAPPDATA")
                        ?: Paths.get(System.getProperty("user.home"), "AppData", "Local").toString()
                    val doppelDir = Paths.get(localAppData, "Doppel").toAbsolutePath()
                    val legacyDir = Paths.get(localAppData, "YokaiWin").toAbsolutePath()
                    if (!Files.exists(doppelDir) && Files.exists(legacyDir)) {
                        runCatching { Files.move(legacyDir, doppelDir) }
                    }
                    if (Files.exists(doppelDir) || !Files.exists(legacyDir)) doppelDir else legacyDir
                }
            }
            val devCefDir = if (devBuildDir != null && Files.exists(Paths.get("build", "jcef", "release"))) {
                Paths.get("build", "jcef").toAbsolutePath()
            } else {
                root / "jcef"
            }
            return DesktopPaths(
                rootDir = root,
                androidCompatRoot = root / "androidcompat",
                jcefDir = devCefDir,
                jcefCacheDir = root / "jcef-cache",
                imageCacheDir = root / "image-cache",
                downloadsDir = root / "downloads",
                databaseFile = root / "yokai-desktop.db",
                syncDatabaseFile = root / "yokai-sync.db",
            )
        }
    }
}

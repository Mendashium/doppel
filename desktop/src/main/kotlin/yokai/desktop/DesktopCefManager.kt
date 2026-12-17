@file:OptIn(kotlin.io.path.ExperimentalPathApi::class)

package yokai.desktop

import com.jetbrains.cef.JCefAppConfig
import java.io.BufferedOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.outputStream
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.streams.asSequence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.cef.CefApp
import org.cef.CefClient
import org.cef.CefSettings.LogSeverity
import xyz.nulldev.androidcompat.webkit.CefHelper

/**
 * Manages downloading and initializing JetBrains JCEF Chromium binaries on Windows.
 * Adapted from Suwayomi-Server CEFManager (MPL 2.0).
 */
class DesktopCefManager(
    private val cefDir: Path,
    private val cacheDir: Path,
) {
    companion object {
        private const val JCEF_VERSION = "144.0.15-g72717cf-chromium-144.0.7559.172-api-1.21-262-b37"
        private const val JCEF_JBR_RELEASE = "jbr-release-25.0.4b508.27"
        private val URL_REGEX = "(https?://|www.)[-a-zA-Z0-9+&@#/%?=~_|!:.;]*[-a-zA-Z0-9+&@#/%=~_|]".toRegex()
    }

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    @Volatile
    private var started = false

    fun registerHooks() {
        CefHelper.requestStart = {
            if (CefHelper.cefApp.value.getOrNull() == null) {
                ensureInitialized()
            }
        }
        Runtime.getRuntime().addShutdownHook(
            thread(start = false) {
                shutdown()
            },
        )
    }

    fun shutdown() {
        runCatching {
            CefApp.getInstanceIfAny()?.dispose()
        }
    }

    fun createClient(): CefClient {
        ensureInitialized()
        val app = CefHelper.cefApp.value.getOrNull() ?: CefApp.getInstance()
        return app.createClient()
    }

    fun ensureInitialized() {
        if (started && CefHelper.cefApp.value.getOrNull() != null) return
        synchronized(lock) {
            if (started && CefHelper.cefApp.value.getOrNull() != null) return

            try {
                val releaseFile = cefDir / "release"
                if (!isInstallationValid(releaseFile)) {
                    downloadAndExtract(cefDir)
                    check(isInstallationValid(releaseFile)) {
                        "Downloaded JCEF installation in $cefDir did not pass validation"
                    }
                }

                _statusMessage.value = "Starting Chromium WebView..."
                runCatching { System.loadLibrary("jawt") }

                CefHelper.doCreateApp(
                    cefDir = cefDir,
                    cachePath = cacheDir,
                    logSeverity = LogSeverity.LOGSEVERITY_ERROR,
                ) { config: JCefAppConfig ->
                    config.appArgsAsList.remove("--off-screen-rendering-enabled")
                    config.appArgsAsList.remove("--disable-gpu")
                    config.appArgsAsList.remove("--change-stack-guard-on-fork=disable")
                    config.appArgsAsList.remove("--enable-widevine-cdm")
                    config.appArgsAsList.add("--disable-blink-features=AutomationControlled")
                    config.cefSettings.windowless_rendering_enabled = true

                    val osName = System.getProperty("os.name").lowercase()
                    if (osName.contains("win")) {
                        config.getLoader().loadLibrary("chrome_elf")
                        config.getLoader().loadLibrary("libcef")
                    } else if (osName.contains("linux")) {
                        config.getLoader().loadLibrary("cef")
                    }
                    config.getLoader().loadLibrary("jcef")
                }

                val app = CefHelper.cefApp.value.getOrThrow()!!
                started = true

                val initFuture = CompletableFuture<CefApp>()
                app.onInitialization { state ->
                    when (state) {
                        CefApp.CefAppState.INITIALIZED -> initFuture.complete(app)
                        CefApp.CefAppState.SHUTTING_DOWN, CefApp.CefAppState.TERMINATED -> {
                            initFuture.completeExceptionally(CefHelper.CefException("CEF terminated during init: $state"))
                        }
                        else -> Unit
                    }
                }
                initFuture.get(30, TimeUnit.SECONDS)
            } finally {
                _statusMessage.value = null
            }
        }
    }

    private fun isInstallationValid(releaseFile: Path): Boolean {
        if (!releaseFile.exists() || !releaseFile.isRegularFile()) return false
        return runCatching {
            val expectedPrefix = JCEF_VERSION.substringBefore("-chromium")
            releaseFile.readLines()
                .firstOrNull { it.contains("JCEF_VERSION_DETAILED") }
                ?.substringAfter("=")
                ?.trim()
                ?.removeSurrounding("\"")
                ?.substringBefore("-chromium") == expectedPrefix
        }.getOrDefault(false)
    }

    private fun downloadAndExtract(installDir: Path) {
        println("  [JCEF] Downloading Chromium runtime ($JCEF_JBR_RELEASE) to ${installDir.absolutePathString()} ...")
        _statusMessage.value = "Preparing Chromium WebView runtime..."
        if (installDir.exists()) installDir.deleteRecursively()
        installDir.createDirectories()

        val http = OkHttpClient.Builder()
            .followRedirects(true)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()

        val releaseUrl = "https://api.github.com/repos/JetBrains/JetBrainsRuntime/releases/tags/$JCEF_JBR_RELEASE"
        val releaseJson = http.newCall(
            Request.Builder()
                .url(releaseUrl)
                .header("Accept", "application/vnd.github+json")
                .build(),
        ).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Failed to fetch JBR release metadata: HTTP ${resp.code}")
            resp.body.string()
        }

        val downloadUrl = resolveDownloadUrl(releaseJson)
        println("  [JCEF] Fetching $downloadUrl ...")

        val tempDir = createTempDirectory("yokai-jcef-")
        try {
            val archive = tempDir / "jcef.tar.gz"
            http.newCall(Request.Builder().url(downloadUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Failed to download JCEF archive: HTTP ${resp.code}")
                val total = resp.body.contentLength()
                var downloaded = 0L
                var lastPct = -1L
                val buf = ByteArray(128 * 1024)
                resp.body.byteStream().use { input ->
                    archive.outputStream().buffered().use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = downloaded * 100 / total
                                if (pct != lastPct) {
                                    _statusMessage.value = "Downloading Chromium WebView runtime: $pct% (${downloaded / (1024 * 1024)}/${total / (1024 * 1024)} MB)"
                                    if (pct % 10 == 0L) {
                                        println("  [JCEF] Download progress: $pct% (${downloaded / (1024 * 1024)} MB)")
                                    }
                                    lastPct = pct
                                }
                            }
                        }
                    }
                }
            }

            println("  [JCEF] Extracting archive ...")
            _statusMessage.value = "Extracting Chromium WebView runtime..."
            extractTarGz(installDir, archive)
            normalizeWindowsLayout(installDir)
            println("  [JCEF] Ready in ${installDir.absolutePathString()}")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun resolveDownloadUrl(releaseJson: String): String {
        val release = json.decodeFromString<GitHubRelease>(releaseJson)
        val arch = System.getProperty("os.arch").lowercase()
        val archAliases = when {
            arch.contains("aarch64") || arch.contains("arm64") -> listOf("aarch64", "arm64")
            else -> listOf("x64", "amd64", "x86_64")
        }
        val osAliases = when {
            System.getProperty("os.name").lowercase().contains("win") -> listOf("windows", "win")
            System.getProperty("os.name").lowercase().contains("mac") -> listOf("osx", "macos", "mac")
            else -> listOf("linux")
        }

        val bodyUrls = URL_REGEX.findAll(release.body)
            .map { it.value }
            .filter { it.isNotBlank() && !it.endsWith(".checksum", ignoreCase = true) && it.contains("jcef", ignoreCase = true) }
            .toList()

        val candidates = (bodyUrls + release.assets.map { it.downloadUrl })
            .filter { url ->
                url.isNotBlank() &&
                    url.contains("jcef", ignoreCase = true) &&
                    osAliases.any { url.contains(it, ignoreCase = true) } &&
                    archAliases.any { url.contains(it, ignoreCase = true) }
            }
            .sortedWith(
                compareBy<String> { if (it.contains("sdk", ignoreCase = true)) 1 else 0 }
                    .thenBy { if (it.endsWith(".tar.gz", ignoreCase = true)) 0 else 1 },
            )

        return candidates.firstOrNull()
            ?: error("Could not find JCEF binary for os=$osAliases arch=$archAliases in $JCEF_JBR_RELEASE")
    }

    private fun extractTarGz(installDir: Path, archive: Path) {
        archive.inputStream().buffered().use { raw ->
            GzipCompressorInputStream(raw).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        val outPath = (installDir / entry.name).normalize()
                        if (!outPath.startsWith(installDir.normalize())) {
                            throw IOException("Blocked path traversal entry in JCEF archive: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outPath.createDirectories()
                        } else {
                            outPath.parent?.createDirectories()
                            BufferedOutputStream(
                                outPath.outputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                                64 * 1024,
                            ).use { out ->
                                tar.copyTo(out)
                            }
                        }
                    }
                }
            }
        }
        archive.deleteExisting()
    }

    private fun normalizeWindowsLayout(installDir: Path) {
        val releaseFile = Files.walk(installDir).use { s ->
            s.filter(Files::isRegularFile).asSequence().firstOrNull { it.fileName?.toString() == "release" }
        }
        val releaseContent = releaseFile?.readText(Charsets.UTF_8).orEmpty()

        val foundDir = installDir.listDirectoryEntries().firstOrNull { (it / "lib").exists() }
        if (foundDir != null) {
            val target = installDir / "stage-flat"
            target.createDirectories()
            mergeDirectory(foundDir / "lib", target)
            val binDir = foundDir / "bin"
            if (binDir.exists()) {
                mergeDirectory(binDir, target)
            }
            installDir.listDirectoryEntries().forEach { item ->
                if (item != target) {
                    item.deleteRecursively()
                }
            }
            mergeDirectory(target, installDir)
            target.deleteRecursively()
        }

        if (releaseContent.isNotEmpty()) {
            (installDir / "release").writeText(releaseContent)
        }
    }

    private fun mergeDirectory(src: Path, dst: Path) {
        if (!src.exists()) return
        dst.createDirectories()
        src.listDirectoryEntries().forEach { entry ->
            val destEntry = dst / entry.fileName
            if (Files.isDirectory(entry)) {
                mergeDirectory(entry, destEntry)
            } else {
                entry.moveTo(destEntry, overwrite = true)
            }
        }
    }

    @Serializable
    private data class GitHubRelease(
        val body: String = "",
        val assets: List<Asset> = emptyList(),
    ) {
        @Serializable
        data class Asset(
            val name: String = "",
            @SerialName("browser_download_url") val downloadUrl: String = "",
        )
    }
}

package yokai.desktop.downloads

import eu.kanade.tachiyomi.source.online.HttpSource
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Comparator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import yokai.desktop.DesktopAppPreferences
import yokai.desktop.db.Chapter
import yokai.desktop.db.Manga
import yokai.desktop.extensions.DesktopRepoManager

data class ChapterDownloadKey(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
)

enum class DownloadTaskStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED,
}

data class DownloadChapterTask(
    val key: ChapterDownloadKey,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterId: Long,
    val chapterName: String,
    val status: DownloadTaskStatus,
    val downloadedPages: Int = 0,
    val totalPages: Int = 0,
    val error: String? = null,
)

@Serializable
data class DownloadedChapterManifest(
    val sourceId: Long,
    val mangaUrl: String,
    val mangaTitle: String,
    val chapterUrl: String,
    val chapterName: String,
    val pageFiles: List<String>,
    val totalBytes: Long,
    val completedAt: Long,
)

/**
 * Local-only offline chapter downloader and disk store for Windows.
 * Downloaded files and states are never sent to `:sync` or remote sync servers.
 */
class DesktopDownloadManager(
    private val defaultDownloadsDir: Path,
    private val appPreferences: DesktopAppPreferences,
    private val repoManager: DesktopRepoManager,
    private val scope: CoroutineScope,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val queueMutex = Mutex()
    private val tasks = linkedMapOf<ChapterDownloadKey, DownloadChapterTask>()
    private var workerJob: Job? = null

    private val _queueState = MutableStateFlow<List<DownloadChapterTask>>(emptyList())
    val queueState: StateFlow<List<DownloadChapterTask>> = _queueState.asStateFlow()

    private val _downloadedKeys = MutableStateFlow<Set<ChapterDownloadKey>>(emptySet())
    val downloadedKeys: StateFlow<Set<ChapterDownloadKey>> = _downloadedKeys.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            refreshDownloadedIndex()
        }
    }

    fun effectiveDownloadsRoot(): Path {
        val custom = appPreferences.customDownloadDir.get().trim()
        val target = if (custom.isNotBlank()) {
            runCatching { Path.of(custom).toAbsolutePath() }.getOrDefault(defaultDownloadsDir)
        } else {
            defaultDownloadsDir
        }
        runCatching { Files.createDirectories(target) }
        return target
    }

    fun chapterDirectory(sourceId: Long, mangaUrl: String, chapterUrl: String): Path {
        val root = effectiveDownloadsRoot()
        val mangaFolder = "${shortHash(mangaUrl)}_${sanitizeName(mangaUrl.substringAfterLast('/'))}"
        val chapterFolder = "${shortHash(chapterUrl)}_${sanitizeName(chapterUrl.substringAfterLast('/'))}"
        return root.resolve(sourceId.toString()).resolve(mangaFolder).resolve(chapterFolder)
    }

    fun isChapterDownloaded(sourceId: Long, mangaUrl: String, chapterUrl: String): Boolean =
        getDownloadedPageFiles(sourceId, mangaUrl, chapterUrl).isNotEmpty()

    fun getDownloadedPageFiles(sourceId: Long, mangaUrl: String, chapterUrl: String): List<Path> {
        val dir = chapterDirectory(sourceId, mangaUrl, chapterUrl)
        val manifestFile = dir.resolve(COMPLETE_MANIFEST_NAME)
        if (!Files.isRegularFile(manifestFile)) return emptyList()

        val manifest = runCatching {
            json.decodeFromString(DownloadedChapterManifest.serializer(), Files.readString(manifestFile))
        }.getOrNull() ?: return emptyList()

        if (manifest.pageFiles.isEmpty()) return emptyList()
        val paths = manifest.pageFiles.map { dir.resolve(it) }
        return if (paths.all { Files.isRegularFile(it) }) paths else emptyList()
    }

    suspend fun refreshDownloadedIndex() = withContext(Dispatchers.IO) {
        val entries = listAllDownloadedEntries()
        _downloadedKeys.value = entries
            .mapTo(mutableSetOf()) { ChapterDownloadKey(it.sourceId, it.mangaUrl, it.chapterUrl) }
    }

    suspend fun listAllDownloadedEntries(): List<DownloadedChapterManifest> = withContext(Dispatchers.IO) {
        val root = effectiveDownloadsRoot()
        if (!Files.isDirectory(root)) return@withContext emptyList()
        val out = mutableListOf<DownloadedChapterManifest>()
        Files.walk(root, 4).use { stream ->
            stream.filter { it.fileName.toString() == COMPLETE_MANIFEST_NAME && Files.isRegularFile(it) }
                .forEach { manifestPath ->
                    runCatching {
                        json.decodeFromString(
                            DownloadedChapterManifest.serializer(),
                            Files.readString(manifestPath),
                        )
                    }.getOrNull()?.let { out.add(it) }
                }
        }
        out.sortedByDescending { it.completedAt }
    }

    suspend fun enqueueChapter(manga: Manga, chapter: Chapter) {
        enqueueChapters(manga, listOf(chapter))
    }

    suspend fun enqueueChapters(manga: Manga, chapters: List<Chapter>) {
        if (chapters.isEmpty()) return
        queueMutex.withLock {
            for (ch in chapters) {
                val key = ChapterDownloadKey(manga.source, manga.url, ch.url)
                if (isChapterDownloaded(key.sourceId, key.mangaUrl, key.chapterUrl)) continue
                val existing = tasks[key]
                if (existing != null &&
                    (existing.status == DownloadTaskStatus.QUEUED || existing.status == DownloadTaskStatus.DOWNLOADING)
                ) {
                    continue
                }
                tasks[key] = DownloadChapterTask(
                    key = key,
                    mangaId = manga._id,
                    mangaTitle = manga.title,
                    chapterId = ch._id,
                    chapterName = ch.name,
                    status = DownloadTaskStatus.QUEUED,
                )
            }
            publishQueueLocked()
            ensureWorkerRunningLocked()
        }
    }

    fun pause() {
        _isPaused.value = true
    }

    fun resume() {
        _isPaused.value = false
        scope.launch {
            queueMutex.withLock {
                ensureWorkerRunningLocked()
            }
        }
    }

    fun cancelTask(key: ChapterDownloadKey) {
        scope.launch {
            queueMutex.withLock {
                tasks.remove(key)
                publishQueueLocked()
            }
        }
    }

    fun retryTask(key: ChapterDownloadKey) {
        scope.launch {
            queueMutex.withLock {
                val existing = tasks[key] ?: return@withLock
                tasks[key] = existing.copy(
                    status = DownloadTaskStatus.QUEUED,
                    downloadedPages = 0,
                    error = null,
                )
                publishQueueLocked()
                ensureWorkerRunningLocked()
            }
        }
    }

    fun clearCompletedOrFailed() {
        scope.launch {
            queueMutex.withLock {
                tasks.entries.removeAll { (_, task) ->
                    task.status == DownloadTaskStatus.COMPLETED || task.status == DownloadTaskStatus.FAILED
                }
                publishQueueLocked()
            }
        }
    }

    suspend fun deleteChapterDownload(sourceId: Long, mangaUrl: String, chapterUrl: String) {
        val key = ChapterDownloadKey(sourceId, mangaUrl, chapterUrl)
        withContext(Dispatchers.IO) {
            deleteDirectoryTree(chapterDirectory(sourceId, mangaUrl, chapterUrl))
        }
        queueMutex.withLock {
            if (tasks[key]?.status == DownloadTaskStatus.COMPLETED) {
                tasks.remove(key)
            }
            publishQueueLocked()
        }
        refreshDownloadedIndex()
    }

    suspend fun deleteAllDownloads() {
        withContext(Dispatchers.IO) {
            val root = effectiveDownloadsRoot()
            deleteDirectoryTree(root)
            Files.createDirectories(root)
        }
        queueMutex.withLock {
            tasks.clear()
            publishQueueLocked()
        }
        refreshDownloadedIndex()
    }

    private fun publishQueueLocked() {
        _queueState.value = tasks.values.toList()
    }

    private fun ensureWorkerRunningLocked() {
        if (workerJob?.isActive == true || _isPaused.value) return
        val hasQueued = tasks.values.any { it.status == DownloadTaskStatus.QUEUED }
        if (!hasQueued) return

        workerJob = scope.launch(Dispatchers.IO) {
            processQueue()
        }
    }

    private suspend fun processQueue() {
        val concurrency = appPreferences.downloadConcurrency.get()
            .coerceIn(DesktopAppPreferences.MIN_DOWNLOAD_CONCURRENCY, DesktopAppPreferences.MAX_DOWNLOAD_CONCURRENCY)
        val semaphore = Semaphore(concurrency)

        while (!_isPaused.value) {
            val batch = queueMutex.withLock {
                val queued = tasks.values
                    .filter { it.status == DownloadTaskStatus.QUEUED }
                    .take(concurrency)
                queued.forEach { task ->
                    tasks[task.key] = task.copy(status = DownloadTaskStatus.DOWNLOADING, error = null)
                }
                if (queued.isNotEmpty()) publishQueueLocked()
                queued
            }
            if (batch.isEmpty()) break

            coroutineScope {
                batch.map { task ->
                    async {
                        semaphore.withPermit {
                            runDownloadTask(task)
                        }
                    }
                }.awaitAll()
            }
        }
    }

    private suspend fun runDownloadTask(task: DownloadChapterTask) {
        val source = repoManager.sourceById(task.key.sourceId) as? HttpSource
        if (source == null) {
            markFailed(task.key, "Source #${task.key.sourceId} is unavailable")
            return
        }

        val chapterDir = chapterDirectory(task.key.sourceId, task.key.mangaUrl, task.key.chapterUrl)
        runCatching {
            val sChapter = eu.kanade.tachiyomi.source.model.SChapter.create().apply {
                url = task.key.chapterUrl
                name = task.chapterName
            }
            val pages = source.getPageList(sChapter)
            if (pages.isEmpty()) {
                error("Source returned 0 pages")
            }

            updateTask(task.key) { it.copy(totalPages = pages.size, downloadedPages = 0) }
            Files.createDirectories(chapterDir)

            val savedFileNames = mutableListOf<String>()
            var totalBytes = 0L

            pages.forEachIndexed { idx, page ->
                if (_isPaused.value) {
                    throw CancellationException("Paused by user")
                }
                val stillPresent = queueMutex.withLock { tasks.containsKey(task.key) }
                if (!stillPresent) {
                    throw CancellationException("Cancelled by user")
                }

                if (page.imageUrl.isNullOrBlank()) {
                    page.imageUrl = source.getImageUrl(page)
                }

                val (bytes, ext) = source.getImage(page).use { resp ->
                    val contentType = resp.header("Content-Type")
                    val rawBytes = resp.body.bytes()
                    rawBytes to detectImageExtension(contentType, rawBytes)
                }

                val fileName = "%04d.%s".format(idx, ext)
                val targetFile = chapterDir.resolve(fileName)
                val tmpFile = chapterDir.resolve("$fileName.tmp")
                Files.write(tmpFile, bytes)
                Files.move(tmpFile, targetFile, StandardCopyOption.REPLACE_EXISTING)

                savedFileNames.add(fileName)
                totalBytes += bytes.size
                updateTask(task.key) { it.copy(downloadedPages = idx + 1, totalPages = pages.size) }
            }

            val manifest = DownloadedChapterManifest(
                sourceId = task.key.sourceId,
                mangaUrl = task.key.mangaUrl,
                mangaTitle = task.mangaTitle,
                chapterUrl = task.key.chapterUrl,
                chapterName = task.chapterName,
                pageFiles = savedFileNames,
                totalBytes = totalBytes,
                completedAt = System.currentTimeMillis(),
            )
            val manifestTmp = chapterDir.resolve("$COMPLETE_MANIFEST_NAME.tmp")
            val manifestTarget = chapterDir.resolve(COMPLETE_MANIFEST_NAME)
            Files.writeString(manifestTmp, json.encodeToString(DownloadedChapterManifest.serializer(), manifest))
            Files.move(manifestTmp, manifestTarget, StandardCopyOption.REPLACE_EXISTING)
        }.onSuccess {
            updateTask(task.key) { it.copy(status = DownloadTaskStatus.COMPLETED, error = null) }
            refreshDownloadedIndex()
        }.onFailure { err ->
            if (err is CancellationException) {
                queueMutex.withLock {
                    if (tasks.containsKey(task.key)) {
                        tasks[task.key] = tasks[task.key]!!.copy(status = DownloadTaskStatus.QUEUED)
                        publishQueueLocked()
                    }
                }
            } else {
                markFailed(task.key, err.message ?: err::class.java.simpleName)
            }
        }
    }

    private suspend fun updateTask(key: ChapterDownloadKey, transform: (DownloadChapterTask) -> DownloadChapterTask) {
        queueMutex.withLock {
            val current = tasks[key] ?: return@withLock
            tasks[key] = transform(current)
            publishQueueLocked()
        }
    }

    private suspend fun markFailed(key: ChapterDownloadKey, reason: String) {
        updateTask(key) { it.copy(status = DownloadTaskStatus.FAILED, error = reason) }
    }

    companion object {
        private const val COMPLETE_MANIFEST_NAME = ".complete.json"

        internal fun sanitizeName(raw: String): String {
            val cleaned = raw
                .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
                .trim(' ', '.')
            return cleaned.take(40).ifBlank { "item" }
        }

        internal fun shortHash(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }

        internal fun detectImageExtension(contentType: String?, bytes: ByteArray): String {
            if (bytes.size >= 4) {
                // PNG: 89 50 4E 47
                if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                    bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
                ) {
                    return "png"
                }
                // GIF: 47 49 46
                if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) {
                    return "gif"
                }
                // WEBP: RIFF....WEBP
                if (bytes.size >= 12 &&
                    bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                    bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() &&
                    bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
                ) {
                    return "webp"
                }
            }
            val ct = contentType?.lowercase().orEmpty()
            return when {
                "png" in ct -> "png"
                "webp" in ct -> "webp"
                "gif" in ct -> "gif"
                "avif" in ct -> "avif"
                else -> "jpg"
            }
        }

        internal fun deleteDirectoryTree(path: Path) {
            if (!Files.exists(path)) return
            Files.walk(path).use { walk ->
                walk.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }

        fun calculateDirectorySizeBytes(path: Path): Long {
            if (!Files.exists(path)) return 0L
            var total = 0L
            Files.walk(path).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach {
                    total += runCatching { Files.size(it) }.getOrDefault(0L)
                }
            }
            return total
        }
    }
}

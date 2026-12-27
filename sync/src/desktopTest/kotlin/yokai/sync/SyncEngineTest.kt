package yokai.sync

import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

@OptIn(ExperimentalPathApi::class)
class SyncEngineTest {

    private class MemoryChapterBridge(
        val chapters: MutableMap<Triple<Long, String, String>, ChapterProgressSnapshot> = mutableMapOf(),
        val missingKeys: MutableSet<Triple<Long, String, String>> = mutableSetOf(),
    ) : SyncLocalChapterBridge {
        override suspend fun snapshotExistingProgress(): List<ChapterProgressSnapshot> =
            chapters.values.toList()

        override suspend fun applyRemoteProgress(progress: RemoteChapterProgress): Boolean {
            val key = Triple(progress.sourceId, progress.mangaUrl, progress.chapterUrl)
            if (key in missingKeys) return false
            chapters[key] = ChapterProgressSnapshot(
                sourceId = progress.sourceId,
                mangaUrl = progress.mangaUrl,
                chapterUrl = progress.chapterUrl,
                read = progress.read,
                bookmark = progress.bookmark,
                pageNumber = progress.pageNumber,
                offsetFraction = progress.offsetFraction,
            )
            return true
        }
    }

    private class InMemoryServerTransport : SyncTransport {
        var failNextRequests: Boolean = false
        private var seqCounter = 0L
        private val records = mutableMapOf<Triple<Long, String, String>, Stored>()
        val pushedRequests = mutableListOf<PushRequestPayload>()

        private data class Stored(
            val sourceId: Long,
            val mangaUrl: String,
            val chapterUrl: String,
            val read: Boolean,
            val bookmark: Boolean,
            val pageNumber: Int,
            val offsetFraction: Float,
            val revision: Long,
            val seq: Long,
            val editedAt: Long,
            val updatedBy: String,
        )

        override suspend fun push(
            serverUrl: String,
            bearerToken: String,
            request: PushRequestPayload,
        ): PushResponsePayload {
            if (failNextRequests) {
                throw IllegalStateException("Offline")
            }
            pushedRequests.add(request)
            val serverNow = request.clientNow + 10L
            val results = request.changes.map { ch ->
                val key = Triple(ch.sourceId, ch.mangaUrl, ch.chapterUrl)
                val existing = records[key]
                val isEmpty = !ch.read && !ch.bookmark && ch.pageNumber <= 0 && ch.offsetFraction <= 0f
                if (ch.isFirstSync && isEmpty) {
                    PushItemResult(
                        sourceId = ch.sourceId,
                        mangaUrl = ch.mangaUrl,
                        chapterUrl = ch.chapterUrl,
                        status = "ignored_empty",
                        record = existing?.toSyncedRecord() ?: SyncedProgressRecord(false, false, 0, 0f, 0, 0, 0, bearerToken),
                    )
                } else if (existing == null || existing.revision == ch.baseRevision || ch.editedAt > existing.editedAt) {
                    val rev = (existing?.revision ?: 0L) + 1L
                    val seq = ++seqCounter
                    val next = Stored(
                        sourceId = ch.sourceId,
                        mangaUrl = ch.mangaUrl,
                        chapterUrl = ch.chapterUrl,
                        read = ch.read,
                        bookmark = ch.bookmark,
                        pageNumber = ch.pageNumber,
                        offsetFraction = ch.offsetFraction,
                        revision = rev,
                        seq = seq,
                        editedAt = ch.editedAt,
                        updatedBy = bearerToken,
                    )
                    records[key] = next
                    val status = if (existing == null || existing.revision == ch.baseRevision) "accepted" else "conflict_client_won"
                    PushItemResult(ch.sourceId, ch.mangaUrl, ch.chapterUrl, status, next.toSyncedRecord())
                } else {
                    PushItemResult(ch.sourceId, ch.mangaUrl, ch.chapterUrl, "conflict_server_won", existing.toSyncedRecord())
                }
            }
            return PushResponsePayload(serverNow = serverNow, results = results)
        }

        override suspend fun pull(
            serverUrl: String,
            bearerToken: String,
            afterSeq: Long,
            limit: Int,
        ): PullResponsePayload {
            if (failNextRequests) {
                throw IllegalStateException("Offline")
            }
            val matching = records.values
                .filter { it.seq > afterSeq }
                .sortedBy { it.seq }
            val page = matching.take(limit)
            return PullResponsePayload(
                serverNow = System.currentTimeMillis(),
                latestSeq = page.lastOrNull()?.seq ?: afterSeq,
                hasMore = matching.size > limit,
                changes = page.map {
                    PulledProgressItem(
                        sourceId = it.sourceId,
                        mangaUrl = it.mangaUrl,
                        chapterUrl = it.chapterUrl,
                        read = it.read,
                        bookmark = it.bookmark,
                        pageNumber = it.pageNumber,
                        offsetFraction = it.offsetFraction,
                        revision = it.revision,
                        seq = it.seq,
                        editedAt = it.editedAt,
                        updatedBy = it.updatedBy,
                    )
                },
            )
        }

        private fun Stored.toSyncedRecord() = SyncedProgressRecord(
            read = read,
            bookmark = bookmark,
            pageNumber = pageNumber,
            offsetFraction = offsetFraction,
            revision = revision,
            seq = seq,
            editedAt = editedAt,
            updatedBy = updatedBy,
        )
    }

    @Test
    fun offlineQueueRetriesPendingEditsInBatchesAndSyncsBothWays() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-sync-engine-test-")
        try {
            val transport = InMemoryServerTransport()

            // PC setup
            val pcPos = ChapterPositionStore(SyncDriverFactory(tempRoot.resolve("pc-sync.db")).createDriver())
            val pcCfg = SyncConfigStore(tempRoot.resolve("pc-cfg.json")).apply {
                save(SyncConfig("https://sync.example", "pc-token-0123456789", enabled = true))
            }
            val pcBridge = MemoryChapterBridge()
            var clock = 100_000L
            val pcEngine = SyncEngine(pcPos, pcCfg, transport, pcBridge, nowMs = { clock++ })

            // Phone setup
            val phonePos = ChapterPositionStore(SyncDriverFactory(tempRoot.resolve("phone-sync.db")).createDriver())
            val phoneCfg = SyncConfigStore(tempRoot.resolve("phone-cfg.json")).apply {
                save(SyncConfig("https://sync.example", "phone-token-01234567", enabled = true))
            }
            val phoneBridge = MemoryChapterBridge(
                missingKeys = mutableSetOf(Triple(1L, "/m/later", "/c/5")),
            )
            val phoneEngine = SyncEngine(phonePos, phoneCfg, transport, phoneBridge, nowMs = { clock++ })

            // 1. Offline queuing on PC (27 distinct chapters to exercise batch size = 25)
            transport.failNextRequests = true
            for (i in 1..27) {
                pcEngine.enqueueLocalChange(
                    sourceId = 1L,
                    mangaUrl = "/m/test",
                    chapterUrl = "/c/$i",
                    read = i < 5,
                    bookmark = i == 3,
                    pageNumber = i,
                    offsetFraction = 0.25f,
                    editedAt = 10_000L + i,
                )
            }
            pcEngine.enqueueLocalChange(
                sourceId = 1L,
                mangaUrl = "/m/later",
                chapterUrl = "/c/5",
                read = false,
                bookmark = true,
                pageNumber = 9,
                offsetFraction = 0.72f,
                editedAt = 11_000L,
            )

            val failedSync = pcEngine.syncNow()
            assertTrue(failedSync.isFailure)
            assertEquals(28L, pcEngine.status.value.pendingOutboxCount)

            // 2. Network returns -> PC flushes 28 changes in 2 batches (25 + 3)
            transport.failNextRequests = false
            val pcSuccess = pcEngine.syncNow()
            assertTrue(pcSuccess.isSuccess)
            assertEquals(0L, pcEngine.status.value.pendingOutboxCount)
            assertEquals(listOf(25, 3), transport.pushedRequests.map { it.changes.size })

            // 3. Phone syncs: /m/test applies immediately; /m/later is unknown locally so it stashes in pending
            val phoneSync = phoneEngine.syncNow()
            assertTrue(phoneSync.isSuccess)
            val ch3 = phoneBridge.chapters[Triple(1L, "/m/test", "/c/3")]!!
            assertTrue(ch3.read)
            assertTrue(ch3.bookmark)
            assertEquals(3, ch3.pageNumber)
            assertFalse(phoneBridge.chapters.containsKey(Triple(1L, "/m/later", "/c/5")))

            // 4. Phone later adds /m/later and calls applyPendingForManga
            phoneBridge.missingKeys.remove(Triple(1L, "/m/later", "/c/5"))
            val appliedPending = phoneEngine.applyPendingForManga(1L, "/m/later")
            assertEquals(1, appliedPending)
            val deferred = phoneBridge.chapters[Triple(1L, "/m/later", "/c/5")]!!
            assertTrue(deferred.bookmark)
            assertEquals(9, deferred.pageNumber)
            assertEquals(0.72f, deferred.offsetFraction, 0.001f)
            assertEquals(0.72f, phonePos.getPosition(1L, "/m/later", "/c/5")!!.offsetFraction, 0.001f)

            // 5. Phone marks chapter 3 unread again; PC pulls the mark-unread change
            phoneEngine.enqueueLocalChange(
                sourceId = 1L,
                mangaUrl = "/m/test",
                chapterUrl = "/c/3",
                read = false,
                bookmark = false,
                pageNumber = 0,
                offsetFraction = 0f,
                editedAt = 20_000L,
            )
            assertTrue(phoneEngine.syncNow().isSuccess)
            assertTrue(pcEngine.syncNow().isSuccess)
            val pcCh3 = pcBridge.chapters[Triple(1L, "/m/test", "/c/3")]!!
            assertFalse(pcCh3.read)
            assertFalse(pcCh3.bookmark)
            assertEquals(0, pcCh3.pageNumber)

            pcPos.close()
            phonePos.close()
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun firstSyncSkipsUntouchedChaptersAndPreservesExistingServerProgress() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-first-sync-test-")
        try {
            val transport = InMemoryServerTransport()
            // Server already has progress pushed earlier by Phone
            transport.push(
                "https://sync.example",
                "phone-token",
                PushRequestPayload(
                    clientNow = 50_000L,
                    changes = listOf(
                        ProgressChangePayload(
                            sourceId = 2L,
                            mangaUrl = "/m/solo",
                            chapterUrl = "/c/1",
                            read = true,
                            bookmark = true,
                            pageNumber = 18,
                            offsetFraction = 0.8f,
                            baseRevision = 0L,
                            editedAt = 50_000L,
                        ),
                    ),
                ),
            )

            // PC has never synced before, with 1 untouched chapter (/c/1) and 1 locally read pre-sync chapter (/c/2)
            val pcPos = ChapterPositionStore(SyncDriverFactory(tempRoot.resolve("pc-first.db")).createDriver())
            val pcCfg = SyncConfigStore(tempRoot.resolve("pc-first.json")).apply {
                save(SyncConfig("https://sync.example", "pc-token", enabled = true))
            }
            val pcBridge = MemoryChapterBridge(
                chapters = mutableMapOf(
                    Triple(2L, "/m/solo", "/c/1") to ChapterProgressSnapshot(2L, "/m/solo", "/c/1", false, false, 0, 0f),
                    Triple(2L, "/m/solo", "/c/2") to ChapterProgressSnapshot(2L, "/m/solo", "/c/2", true, false, 12, 0f),
                ),
            )
            val pcEngine = SyncEngine(pcPos, pcCfg, transport, pcBridge, nowMs = { 90_000L })
            assertTrue(pcEngine.syncNow().isSuccess)

            // /c/1 got Phone's progress; /c/2 was uploaded once as first-sync non-empty; untouched /c/1 was NOT pushed
            assertEquals(18, pcBridge.chapters[Triple(2L, "/m/solo", "/c/1")]!!.pageNumber)
            assertTrue(pcBridge.chapters[Triple(2L, "/m/solo", "/c/1")]!!.read)
            assertEquals(2, transport.pushedRequests.size)
            val pcPushes = transport.pushedRequests.last().changes
            assertEquals(1, pcPushes.size)
            assertEquals("/c/2", pcPushes[0].chapterUrl)
            assertTrue(pcPushes[0].isFirstSync)
            assertEquals(0L, pcPushes[0].editedAt)

            pcPos.close()
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun resetLocalSyncStateClearsOutboxAndResetsCursors() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-reset-sync-test-")
        try {
            val pos = ChapterPositionStore(SyncDriverFactory(tempRoot.resolve("pc.db")).createDriver())
            val cfg = SyncConfigStore(tempRoot.resolve("pc.json")).apply {
                save(SyncConfig("https://sync.example", "pc-token", enabled = true))
            }
            val transport = InMemoryServerTransport()
            val bridge = MemoryChapterBridge()
            val engine = SyncEngine(pos, cfg, transport, bridge, nowMs = { 10_000L })

            engine.enqueueLocalChange(1L, "/m/1", "/c/1", read = true, bookmark = false, pageNumber = 2, offsetFraction = 0.5f, editedAt = 10_000L)
            assertTrue(engine.syncNow().isSuccess)
            assertTrue(engine.status.value.lastSeq > 0L)

            transport.failNextRequests = true
            engine.enqueueLocalChange(1L, "/m/1", "/c/2", read = true, bookmark = false, pageNumber = 3, offsetFraction = 0.1f, editedAt = 11_000L)
            assertTrue(engine.syncNow().isFailure)
            assertEquals(1L, engine.status.value.pendingOutboxCount)

            val reset = engine.resetLocalSyncState()
            assertEquals(0L, reset.pendingOutboxCount)
            assertEquals(0L, reset.lastSeq)
            assertEquals(0L, reset.lastSyncAt)
            assertEquals(null, reset.lastError)

            pos.close()
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

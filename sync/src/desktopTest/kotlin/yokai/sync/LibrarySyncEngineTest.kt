package yokai.sync

import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

@OptIn(ExperimentalPathApi::class)
class LibrarySyncEngineTest {

    private class MemoryChapterBridge : SyncLocalChapterBridge {
        override suspend fun snapshotExistingProgress(): List<ChapterProgressSnapshot> = emptyList()
        override suspend fun applyRemoteProgress(progress: RemoteChapterProgress): Boolean = true
    }

    private class MemoryLibraryBridge : SyncLocalLibraryBridge {
        var nextCatId = 1L
        val categories = linkedMapOf<Long, LocalCategorySnapshot>()
        val library = linkedMapOf<Pair<Long, String>, LocalLibrarySnapshot>()

        fun addLocalCategory(name: String, sortOrder: Int = categories.size): LocalCategorySnapshot {
            val id = nextCatId++
            val cat = LocalCategorySnapshot(id, name, sortOrder, 0)
            categories[id] = cat
            return cat
        }

        override suspend fun snapshotExistingCategories(): List<LocalCategorySnapshot> =
            categories.values.toList()

        override suspend fun snapshotExistingLibraryEntries(): List<LocalLibrarySnapshot> =
            library.values.toList()

        override suspend fun applyRemoteCategory(
            category: RemoteCategoryRecord,
            existingLocalId: Long?,
        ): Long? {
            if (category.deleted) {
                if (existingLocalId != null) {
                    categories.remove(existingLocalId)
                    library.replaceAll { _, entry ->
                        entry.copy(localCategoryIds = entry.localCategoryIds.filterNot { it == existingLocalId })
                    }
                }
                return null
            }

            val resolvedId = existingLocalId
                ?: categories.values.firstOrNull {
                    CategoryIdGenerator.deriveLegacySyncId(it.name) == category.syncId
                }?.localId
                ?: nextCatId++

            categories[resolvedId] = LocalCategorySnapshot(
                localId = resolvedId,
                name = category.name,
                sortOrder = category.sortOrder,
                flags = category.flags,
            )
            return resolvedId
        }

        override suspend fun applyRemoteLibraryEntry(
            entry: RemoteLibraryEntry,
            mappedLocalCategoryIds: List<Long>,
        ) {
            val key = entry.sourceId to entry.mangaUrl
            library[key] = LocalLibrarySnapshot(
                sourceId = entry.sourceId,
                mangaUrl = entry.mangaUrl,
                inLibrary = entry.inLibrary,
                dateAdded = entry.dateAdded,
                title = entry.title,
                author = entry.author,
                artist = entry.artist,
                description = entry.description,
                genres = entry.genres,
                status = entry.status,
                thumbnailUrl = entry.thumbnailUrl,
                localCategoryIds = if (entry.inLibrary) mappedLocalCategoryIds else emptyList(),
            )
        }
    }

    private class FakeCombinedTransport : SyncTransport {
        private var seqCounter = 0L
        private val categories = linkedMapOf<String, RemoteCategoryRecord>()
        private val library = linkedMapOf<Pair<Long, String>, RemoteLibraryEntry>()

        override suspend fun push(
            serverUrl: String,
            bearerToken: String,
            request: PushRequestPayload,
        ): PushResponsePayload {
            val catResults = request.categoryChanges.map { ch ->
                val existing = categories[ch.syncId]
                if (ch.isFirstSync && ch.deleted) {
                    CategoryItemResult(
                        ch.syncId,
                        "ignored_empty",
                        SyncedCategoryRecord(ch.name, ch.sortOrder, ch.flags, true, existing?.revision ?: 0L, existing?.seq ?: 0L, existing?.editedAt ?: 0L, bearerToken),
                    )
                } else if (existing == null || existing.revision == ch.baseRevision || ch.editedAt > existing.editedAt) {
                    val rev = (existing?.revision ?: 0L) + 1L
                    val seq = ++seqCounter
                    val stored = RemoteCategoryRecord(
                        syncId = ch.syncId,
                        name = ch.name,
                        sortOrder = ch.sortOrder,
                        flags = ch.flags,
                        deleted = ch.deleted,
                        revision = rev,
                        seq = seq,
                        editedAt = ch.editedAt,
                        updatedBy = bearerToken,
                    )
                    categories[ch.syncId] = stored
                    CategoryItemResult(
                        ch.syncId,
                        if (existing == null || existing.revision == ch.baseRevision) "accepted" else "conflict_client_won",
                        SyncedCategoryRecord(stored.name, stored.sortOrder, stored.flags, stored.deleted, stored.revision, stored.seq, stored.editedAt, stored.updatedBy),
                    )
                } else {
                    CategoryItemResult(
                        ch.syncId,
                        "conflict_server_won",
                        SyncedCategoryRecord(existing.name, existing.sortOrder, existing.flags, existing.deleted, existing.revision, existing.seq, existing.editedAt, existing.updatedBy),
                    )
                }
            }

            val libResults = request.libraryChanges.map { ch ->
                val key = ch.sourceId to ch.mangaUrl
                val existing = library[key]
                if (ch.isFirstSync && !ch.inLibrary) {
                    LibraryItemResult(
                        ch.sourceId,
                        ch.mangaUrl,
                        "ignored_empty",
                        SyncedLibraryRecord(existing?.inLibrary ?: false, ch.dateAdded, ch.title, revision = existing?.revision ?: 0L, seq = existing?.seq ?: 0L, editedAt = existing?.editedAt ?: 0L, updatedBy = bearerToken),
                    )
                } else if (existing == null || existing.revision == ch.baseRevision || ch.editedAt > existing.editedAt) {
                    val rev = (existing?.revision ?: 0L) + 1L
                    val seq = ++seqCounter
                    val stored = RemoteLibraryEntry(
                        sourceId = ch.sourceId,
                        mangaUrl = ch.mangaUrl,
                        inLibrary = ch.inLibrary,
                        dateAdded = ch.dateAdded,
                        title = ch.title,
                        author = ch.author,
                        artist = ch.artist,
                        description = ch.description,
                        genres = ch.genres,
                        status = ch.status,
                        thumbnailUrl = ch.thumbnailUrl,
                        categoryIds = if (ch.inLibrary) ch.categoryIds else emptyList(),
                        revision = rev,
                        seq = seq,
                        editedAt = ch.editedAt,
                        updatedBy = bearerToken,
                    )
                    library[key] = stored
                    LibraryItemResult(
                        ch.sourceId,
                        ch.mangaUrl,
                        if (existing == null || existing.revision == ch.baseRevision) "accepted" else "conflict_client_won",
                        SyncedLibraryRecord(stored.inLibrary, stored.dateAdded, stored.title, stored.author, stored.artist, stored.description, stored.genres, stored.status, stored.thumbnailUrl, stored.categoryIds, stored.revision, stored.seq, stored.editedAt, stored.updatedBy),
                    )
                } else {
                    LibraryItemResult(
                        ch.sourceId,
                        ch.mangaUrl,
                        "conflict_server_won",
                        SyncedLibraryRecord(existing.inLibrary, existing.dateAdded, existing.title, existing.author, existing.artist, existing.description, existing.genres, existing.status, existing.thumbnailUrl, existing.categoryIds, existing.revision, existing.seq, existing.editedAt, existing.updatedBy),
                    )
                }
            }

            return PushResponsePayload(
                serverNow = request.clientNow + 5L,
                categoryResults = catResults,
                libraryResults = libResults,
            )
        }

        override suspend fun pull(
            serverUrl: String,
            bearerToken: String,
            afterSeq: Long,
            limit: Int,
        ): PullResponsePayload {
            val cats = categories.values.filter { it.seq > afterSeq }
            val libs = library.values.filter { it.seq > afterSeq }
            val maxSeq = maxOf(cats.maxOfOrNull { it.seq } ?: afterSeq, libs.maxOfOrNull { it.seq } ?: afterSeq)
            return PullResponsePayload(
                serverNow = System.currentTimeMillis(),
                latestSeq = maxSeq,
                hasMore = false,
                categoryChanges = cats.map {
                    PulledCategoryItem(it.syncId, it.name, it.sortOrder, it.flags, it.deleted, it.revision, it.seq, it.editedAt, it.updatedBy)
                },
                libraryChanges = libs.map {
                    PulledLibraryItem(it.sourceId, it.mangaUrl, it.inLibrary, it.dateAdded, it.title, it.author, it.artist, it.description, it.genres, it.status, it.thumbnailUrl, it.categoryIds, it.revision, it.seq, it.editedAt, it.updatedBy)
                },
            )
        }
    }

    @Test
    fun legacyCategoryIdsMergeWithoutDuplicatesAndRenamesPreserveSyncIdAcrossDevices() = runBlocking {
        val tempRoot = Files.createTempDirectory("yokai-lib-sync-test-")
        try {
            val transport = FakeCombinedTransport()
            var clock = 100_000L

            val pcPos = ChapterPositionStore(SyncDriverFactory(tempRoot.resolve("pc.db")).createDriver())
            val pcCfg = SyncConfigStore(tempRoot.resolve("pc.json")).apply {
                save(SyncConfig("https://sync.example", "pc-token", enabled = true))
            }
            val pcLibBridge = MemoryLibraryBridge()
            val pcCatAction = pcLibBridge.addLocalCategory("Action")
            pcLibBridge.library[1L to "/m/one"] = LocalLibrarySnapshot(
                sourceId = 1L,
                mangaUrl = "/m/one",
                inLibrary = true,
                dateAdded = 50_000L,
                title = "Solo Series",
                localCategoryIds = listOf(pcCatAction.localId),
            )
            val pcEngine = SyncEngine(pcPos, pcCfg, transport, MemoryChapterBridge(), pcLibBridge, nowMs = { clock++ })

            val phonePos = ChapterPositionStore(SyncDriverFactory(tempRoot.resolve("phone.db")).createDriver())
            val phoneCfg = SyncConfigStore(tempRoot.resolve("phone.json")).apply {
                save(SyncConfig("https://sync.example", "phone-token", enabled = true))
            }
            val phoneLibBridge = MemoryLibraryBridge()
            // Different local ID (e.g. after 2 dummy categories) AND whitespace/casing difference pre-sync
            phoneLibBridge.addLocalCategory("Temp1")
            phoneLibBridge.addLocalCategory("Temp2")
            val phoneCatAction = phoneLibBridge.addLocalCategory("  action ")
            assertNotEquals(pcCatAction.localId, phoneCatAction.localId)
            val phoneEngine = SyncEngine(phonePos, phoneCfg, transport, MemoryChapterBridge(), phoneLibBridge, nowMs = { clock++ })

            // 1. Both devices run first sync
            assertTrue(pcEngine.syncNow().isSuccess)
            assertTrue(phoneEngine.syncNow().isSuccess)

            // Phone received "Solo Series" AND mapped its existing "  action " without duplicating!
            assertEquals(3, phoneLibBridge.categories.size)
            val phoneSolo = phoneLibBridge.library[1L to "/m/one"]!!
            assertTrue(phoneSolo.inLibrary)
            assertEquals(listOf(phoneCatAction.localId), phoneSolo.localCategoryIds)

            // 2. Phone renames "  action " -> "Favorite Action" and creates a brand new post-sync category "Sci-Fi"
            val oldSyncId = pcPos.db.syncQueries.selectCategorySyncIdByLocalId(pcCatAction.localId).executeAsOne()
            phoneLibBridge.categories[phoneCatAction.localId] = phoneCatAction.copy(name = "Favorite Action")
            phoneEngine.enqueueLocalCategoryChange(phoneCatAction.localId, "Favorite Action", 2, 0, deleted = false)
            val sciFi = phoneLibBridge.addLocalCategory("Sci-Fi")
            phoneEngine.enqueueLocalCategoryChange(sciFi.localId, "Sci-Fi", 3, 0, deleted = false)

            assertTrue(phoneEngine.syncNow().isSuccess)
            assertTrue(pcEngine.syncNow().isSuccess)

            assertEquals("Favorite Action", pcLibBridge.categories[pcCatAction.localId]!!.name)
            assertEquals(oldSyncId, pcPos.db.syncQueries.selectCategorySyncIdByLocalId(pcCatAction.localId).executeAsOne())
            assertTrue(pcLibBridge.categories.values.any { it.name == "Sci-Fi" })

            // 3. PC removes "Solo Series" -> Phone sees removal (`inLibrary = false`)
            pcLibBridge.library[1L to "/m/one"] = pcLibBridge.library[1L to "/m/one"]!!.copy(
                inLibrary = false,
                localCategoryIds = emptyList(),
            )
            pcEngine.enqueueLocalLibraryChange(
                sourceId = 1L,
                mangaUrl = "/m/one",
                inLibrary = false,
                dateAdded = 50_000L,
                title = "Solo Series",
            )
            assertTrue(pcEngine.syncNow().isSuccess)
            assertTrue(phoneEngine.syncNow().isSuccess)
            assertFalse(phoneLibBridge.library[1L to "/m/one"]!!.inLibrary)

            // 4. PC deletes "Sci-Fi" -> Phone deletes it too
            val pcSciFiId = pcLibBridge.categories.values.first { it.name == "Sci-Fi" }.localId
            pcLibBridge.categories.remove(pcSciFiId)
            pcEngine.enqueueLocalCategoryChange(pcSciFiId, "Sci-Fi", 3, 0, deleted = true)
            assertTrue(pcEngine.syncNow().isSuccess)
            assertTrue(phoneEngine.syncNow().isSuccess)
            assertFalse(phoneLibBridge.categories.values.any { it.name == "Sci-Fi" })

            pcPos.close()
            phonePos.close()
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

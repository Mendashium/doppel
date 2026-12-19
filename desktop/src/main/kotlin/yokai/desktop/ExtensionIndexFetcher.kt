@file:OptIn(ExperimentalSerializationApi::class)

package yokai.desktop

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import okio.BufferedSource
import okio.buffer
import okio.gzip

@Serializable
data class ExtensionIndexDto(
    @ProtoNumber(1) val name: String = "",
    @ProtoNumber(2) val badgeLabel: String = "",
    @ProtoNumber(3) val signingKey: String = "",
    @ProtoNumber(4) val contact: Contact? = null,
    @ProtoNumber(101) val extensionList: ExtensionList? = null,
    @ProtoNumber(102) val extensionListUrl: String? = null,
) {
    @Serializable
    data class Contact(
        @ProtoNumber(1) val website: String = "",
        @ProtoNumber(2) val discord: String? = null,
    )

    @Serializable
    data class ExtensionList(
        @ProtoNumber(1) val extensions: List<ExtensionEntry> = emptyList(),
    )

    @Serializable
    data class ExtensionEntry(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val packageName: String = "",
        @ProtoNumber(3) val resources: Resources? = null,
        @ProtoNumber(4) val extensionLib: String = "",
        @ProtoNumber(5) val versionCode: Long = 0,
        @ProtoNumber(6) val versionName: String = "",
        @ProtoNumber(7) val contentWarning: ContentWarning = ContentWarning.UNSPECIFIED,
        @ProtoNumber(8) val sources: List<SourceEntry> = emptyList(),
    )

    @Serializable
    data class Resources(
        @ProtoNumber(1) val apkUrl: String = "",
        @ProtoNumber(2) val iconUrl: String = "",
    )

    @Serializable
    data class SourceEntry(
        @ProtoNumber(1) val id: Long = 0,
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val language: String = "",
        @ProtoNumber(4) val homeUrl: String = "",
    )

    @Serializable
    enum class ContentWarning {
        @ProtoNumber(0)
        UNSPECIFIED,

        @ProtoNumber(1)
        SAFE,

        @ProtoNumber(2)
        MIXED,

        @ProtoNumber(3)
        NSFW,
    }
}

@OptIn(ExperimentalSerializationApi::class)
class ExtensionIndexFetcher(
    private val network: NetworkHelper,
    private val protoBuf: ProtoBuf,
) {
    suspend fun fetchIndex(indexUrl: String): List<ExtensionIndexDto.ExtensionEntry> {
        val response = network.client.newCall(GET(indexUrl)).awaitSuccess()
        val bytes = response.body.source().decompressIfGzipped().use { it.readByteArray() }
        return protoBuf.decodeFromByteArray<ExtensionIndexDto>(bytes)
            .extensionList
            ?.extensions
            .orEmpty()
    }

    fun resolveApkUrl(repoRootUrl: String, entry: ExtensionIndexDto.ExtensionEntry): String {
        val rawUrl = entry.resources?.apkUrl.orEmpty()
        require(rawUrl.isNotBlank()) { "Missing apkUrl for ${entry.packageName}" }
        return if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            val base = repoRootUrl.trimEnd('/')
            val path = rawUrl.trimStart('/')
            if (path.startsWith("apk/")) "$base/$path" else "$base/apk/$path"
        }
    }

    private fun BufferedSource.decompressIfGzipped(): BufferedSource {
        val isGzip = peek().use { peeked ->
            try {
                peeked.readShort().toInt() and 0xFFFF == 0x1f8b
            } catch (_: Exception) {
                false
            }
        }
        return if (isGzip) gzip().buffer() else this
    }
}

package yokai.sync

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class OkHttpSyncTransport(
    private val client: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
) : SyncTransport {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun push(
        serverUrl: String,
        bearerToken: String,
        request: PushRequestPayload,
    ): PushResponsePayload = withContext(Dispatchers.IO) {
        val baseUrl = serverUrl.trimEnd('/')
        val bodyStr = json.encodeToString(PushRequestPayload.serializer(), request)
        val httpReq = Request.Builder()
            .url("$baseUrl/sync/push")
            .header("Authorization", "Bearer $bearerToken")
            .post(bodyStr.toRequestBody(jsonMediaType))
            .build()

        client.newCall(httpReq).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("Sync push failed (${resp.code}): $raw")
            }
            json.decodeFromString(PushResponsePayload.serializer(), raw)
        }
    }

    override suspend fun pull(
        serverUrl: String,
        bearerToken: String,
        afterSeq: Long,
        limit: Int,
    ): PullResponsePayload = withContext(Dispatchers.IO) {
        val baseUrl = serverUrl.trimEnd('/')
        val httpReq = Request.Builder()
            .url("$baseUrl/sync/pull?after_seq=$afterSeq&limit=$limit")
            .header("Authorization", "Bearer $bearerToken")
            .get()
            .build()

        client.newCall(httpReq).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                throw IOException("Sync pull failed (${resp.code}): $raw")
            }
            json.decodeFromString(PullResponsePayload.serializer(), raw)
        }
    }
}

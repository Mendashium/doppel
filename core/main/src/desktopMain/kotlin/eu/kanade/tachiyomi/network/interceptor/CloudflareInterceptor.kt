package eu.kanade.tachiyomi.network.interceptor

import android.content.Context
import eu.kanade.tachiyomi.network.DesktopCookieJar
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup

class CloudflareChallengeException(
    val statusCode: Int,
    val url: String,
    val serverHeader: String?,
    val isCaptchaChallenge: Boolean,
) : IOException(
    "Cloudflare challenge detected (HTTP $statusCode, server=$serverHeader, captchaChallenge=$isCaptchaChallenge) at $url",
)

class CloudflareInterceptor(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
    @Suppress("UNUSED_PARAMETER") private val cookieManager: DesktopCookieJar,
    @Suppress("UNUSED_PARAMETER") private val defaultUserAgentProvider: () -> String,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)

        if (shouldIntercept(response)) {
            val bodyPreview = runCatching { response.peekBody(64 * 1024).string() }.getOrDefault("")
            val doc = Jsoup.parse(bodyPreview, request.url.toString())
            val isCaptchaChallenge =
                doc.getElementById("challenge-error-title") != null ||
                    doc.getElementById("challenge-error-text") != null ||
                    doc.title().contains("Just a moment", ignoreCase = true)
            val code = response.code
            val serverHeader = response.header("Server")
            response.close()
            throw CloudflareChallengeException(
                statusCode = code,
                url = request.url.toString(),
                serverHeader = serverHeader,
                isCaptchaChallenge = isCaptchaChallenge,
            )
        }

        return response
    }

    private fun shouldIntercept(response: Response): Boolean {
        return response.code in ERROR_CODES && response.header("Server") in SERVER_CHECK
    }
}

private val ERROR_CODES = listOf(403, 503)
private val SERVER_CHECK = listOf("cloudflare-nginx", "cloudflare")

package eu.kanade.tachiyomi.network.interceptor

import android.content.Context
import eu.kanade.tachiyomi.network.DesktopCookieJar
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl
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

fun interface DesktopCloudflareSolver {
    /**
     * Resolves a Cloudflare challenge at [url], storing resulting cookies into the shared
     * cookie store and returning the browser's User-Agent string if available.
     */
    fun solve(url: String, userAgent: String, timeoutMs: Long): String?
}

object DesktopCloudflareSolverRegistry {
    @Volatile
    var solver: DesktopCloudflareSolver? = null

    private val hostUserAgents = ConcurrentHashMap<String, String>()

    fun recordHostUserAgent(host: String, userAgent: String) {
        if (userAgent.isNotBlank()) {
            hostUserAgents[host] = userAgent
        }
    }

    fun userAgentForHost(host: String): String? = hostUserAgents[host]

    fun clearHostUserAgent(host: String) {
        hostUserAgents.remove(host)
    }
}

class CloudflareInterceptor(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
    private val cookieManager: DesktopCookieJar,
    private val defaultUserAgentProvider: () -> String,
) : Interceptor {

    private val hostLocks = ConcurrentHashMap<String, Any>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val originalResponse = chain.proceed(originalRequest)

        if (!shouldIntercept(originalResponse)) {
            return originalResponse
        }

        val bodyPreview = runCatching { originalResponse.peekBody(64 * 1024).string() }.getOrDefault("")
        val doc = Jsoup.parse(bodyPreview, originalRequest.url.toString())
        val isCaptchaChallenge =
            doc.getElementById("challenge-error-title") != null ||
                doc.getElementById("challenge-error-text") != null ||
                doc.title().contains("Just a moment", ignoreCase = true)
        val statusCode = originalResponse.code
        val serverHeader = originalResponse.header("Server")
        val url = originalRequest.url.toString()

        val solver = DesktopCloudflareSolverRegistry.solver
        if (solver == null) {
            originalResponse.close()
            throw CloudflareChallengeException(
                statusCode = statusCode,
                url = url,
                serverHeader = serverHeader,
                isCaptchaChallenge = isCaptchaChallenge,
            )
        }

        val sentClearance = cookieManager.get(originalRequest.url)
            .firstOrNull { it.name == "cf_clearance" }
            ?.value

        originalResponse.close()

        val host = originalRequest.url.host
        val lock = hostLocks.computeIfAbsent(host) { Any() }

        val solvedUa = synchronized(lock) {
            val currentClearance = cookieManager.get(originalRequest.url)
                .firstOrNull { it.name == "cf_clearance" }
                ?.value
            val cachedHostUa = DesktopCloudflareSolverRegistry.userAgentForHost(host)

            // Another concurrent request for this host already refreshed cf_clearance while we waited.
            if (!currentClearance.isNullOrBlank() && currentClearance != sentClearance && cachedHostUa != null) {
                return@synchronized cachedHostUa
            }

            cookieManager.remove(originalRequest.url, COOKIE_NAMES, 0)
            val requestUa = originalRequest.header("User-Agent") ?: defaultUserAgentProvider()
            val resolvedUa = solver.solve(url, requestUa, SOLVE_TIMEOUT_MS)
                ?: throw CloudflareChallengeException(
                    statusCode = statusCode,
                    url = url,
                    serverHeader = serverHeader,
                    isCaptchaChallenge = isCaptchaChallenge,
                )

            DesktopCloudflareSolverRegistry.recordHostUserAgent(host, resolvedUa)
            resolvedUa
        }

        val retryRequest = originalRequest.newBuilder()
            .header("User-Agent", solvedUa)
            .build()
        return chain.proceed(retryRequest)
    }

    private fun shouldIntercept(response: Response): Boolean {
        return response.code in ERROR_CODES && response.header("Server") in SERVER_CHECK
    }

    private fun DesktopCookieJar.hasClearance(url: HttpUrl): Boolean =
        get(url).any { it.name == "cf_clearance" }
}

private const val SOLVE_TIMEOUT_MS = 90_000L
private val ERROR_CODES = listOf(403, 503)
private val SERVER_CHECK = listOf("cloudflare-nginx", "cloudflare")
private val COOKIE_NAMES = listOf("cf_clearance")

package yokai.desktop

import android.webkit.CookieManager
import eu.kanade.tachiyomi.network.interceptor.DesktopCloudflareSolver
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.WindowConstants
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefRendering
import org.cef.callback.CefCookieVisitor
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.network.CefCookie
import org.cef.network.CefCookieManager
import org.cef.network.CefRequest

/**
 * Interactive Chromium (JCEF) window that resolves Cloudflare challenges and copies resulting
 * cookies (including HttpOnly `cf_clearance`) and User-Agent back into OkHttp / AndroidCompat.
 *
 * Avoids attaching DevTools (`Runtime.evaluate`) during verification because Cloudflare Turnstile
 * detects CDP sessions and loops.
 */
class DesktopCloudflareSolverImpl(
    private val cefManager: DesktopCefManager,
) : DesktopCloudflareSolver {

    override fun solve(url: String, userAgent: String, timeoutMs: Long): String? =
        openBrowser(url = url, userAgent = userAgent, timeoutMs = timeoutMs, autoCloseOnSuccess = true)

    fun openInteractive(url: String, userAgent: String, timeoutMs: Long = 300_000L): String? =
        openBrowser(url = url, userAgent = userAgent, timeoutMs = timeoutMs, autoCloseOnSuccess = false)

    private fun openBrowser(
        url: String,
        userAgent: String,
        timeoutMs: Long,
        autoCloseOnSuccess: Boolean,
    ): String? {
        val targetUri = URI.create(url)
        val host = targetUri.host ?: return null
        val client = cefManager.createClient()
        val resultFuture = CompletableFuture<String?>()
        val completed = AtomicBoolean(false)
        val disposing = AtomicBoolean(false)

        val currentTitle = AtomicReference("")
        val pageLoaded = AtomicBoolean(false)
        val lastStatusCode = AtomicReference(0)
        val observedUa = AtomicReference<String?>(null)
        val browserRef = AtomicReference<CefBrowser?>(null)
        val frameRef = AtomicReference<JFrame?>(null)
        val statusLabelRef = AtomicReference<JLabel?>(null)

        client.addDisplayHandler(
            object : CefDisplayHandlerAdapter() {
                override fun onTitleChange(browser: CefBrowser?, title: String?) {
                    if (title != null) {
                        currentTitle.set(title)
                    }
                }
            },
        )

        client.addRequestHandler(
            object : CefRequestHandlerAdapter() {
                override fun getResourceRequestHandler(
                    browser: CefBrowser?,
                    frame: CefFrame?,
                    request: CefRequest?,
                    isNavigation: Boolean,
                    isDownload: Boolean,
                    requestInitiator: String?,
                    disableDefaultHandling: BoolRef?,
                ): CefResourceRequestHandler? {
                    return object : CefResourceRequestHandlerAdapter() {
                        override fun onBeforeResourceLoad(
                            browser: CefBrowser?,
                            frame: CefFrame?,
                            request: CefRequest?,
                        ): Boolean {
                            val reqUa = request?.getHeaderByName("User-Agent")
                            if (!reqUa.isNullOrBlank()) {
                                observedUa.compareAndSet(null, reqUa)
                            }
                            return false
                        }
                    }
                }
            },
        )

        client.addLoadHandler(
            object : CefLoadHandlerAdapter() {
                override fun onLoadingStateChange(
                    browser: CefBrowser?,
                    isLoading: Boolean,
                    canGoBack: Boolean,
                    canGoForward: Boolean,
                ) {
                    pageLoaded.set(!isLoading)
                }

                override fun onLoadEnd(browser: CefBrowser?, frame: CefFrame?, httpStatusCode: Int) {
                    if (frame?.isMain == true) {
                        lastStatusCode.set(httpStatusCode)
                        pageLoaded.set(true)
                    }
                }
            },
        )

        fun collectCookiesAndFinish(manualConfirm: Boolean = false) {
            if (completed.get() || disposing.get()) return
            val cefCookies = syncCookiesForHost(url, host)
            val hasClearance = cefCookies.any { it.name == "cf_clearance" }
            val loaded = pageLoaded.get()
            val title = currentTitle.get()
            val status = lastStatusCode.get()
            val isStillChallenge = title.isBlank() ||
                title.contains("Just a moment", ignoreCase = true) ||
                title.contains("Attention Required", ignoreCase = true) ||
                status == 403 ||
                status == 503

            statusLabelRef.get()?.let { label ->
                SwingUtilities.invokeLater {
                    label.text = "  $host | status=$status | cookies=${cefCookies.size} (cf_clearance=$hasClearance) | $title"
                }
            }

            val readyToReturn = manualConfirm ||
                (autoCloseOnSuccess && (
                    (hasClearance && loaded && !isStillChallenge) ||
                        (!isStillChallenge && loaded && status in 200..399 && cefCookies.isNotEmpty())
                    ))

            if (readyToReturn && completed.compareAndSet(false, true)) {
                // Only touch DevTools after verification is complete (fallback UA probe if needed).
                val finalUa = observedUa.get() ?: FALLBACK_WIN_CHROME_UA
                println("  [Cloudflare] Challenge cleared for $host (manual=$manualConfirm, status=$status, cookies=${cefCookies.size}, cf_clearance=$hasClearance, title=\"$title\", ua=$finalUa)")
                resultFuture.complete(finalUa)
            }
        }

        SwingUtilities.invokeLater {
            if (disposing.get() || completed.get()) return@invokeLater
            val browser = client.createBrowser(url, CefRendering.DEFAULT, false)
            browserRef.set(browser)

            val statusLabel = JLabel("  Verifying $host — complete Cloudflare check if shown...")
            statusLabelRef.set(statusLabel)
            val doneBtn = JButton("Use Cookies Now").apply {
                addActionListener {
                    Thread { collectCookiesAndFinish(manualConfirm = true) }.start()
                }
            }
            val topBar = JPanel(BorderLayout()).apply {
                add(statusLabel, BorderLayout.CENTER)
                add(doneBtn, BorderLayout.EAST)
            }

            val frame = JFrame("Cloudflare Verification - $host").apply {
                defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
                preferredSize = Dimension(980, 740)
                layout = BorderLayout()
                add(topBar, BorderLayout.NORTH)
                add(browser.uiComponent, BorderLayout.CENTER)
                pack()
                setLocationRelativeTo(null)
                isAlwaysOnTop = true
                isVisible = true
                toFront()
                isAlwaysOnTop = false
            }
            frameRef.set(frame)

            val pollTimer = Timer(700) {
                if (!completed.get() && !disposing.get()) {
                    Thread { collectCookiesAndFinish(manualConfirm = false) }.start()
                }
            }
            pollTimer.start()

            frame.addWindowListener(
                object : WindowAdapter() {
                    override fun windowClosing(e: WindowEvent?) {
                        pollTimer.stop()
                        if (!completed.get()) {
                            syncCookiesForHost(url, host)
                            if (completed.compareAndSet(false, true)) {
                                resultFuture.complete(observedUa.get())
                            }
                        }
                    }

                    override fun windowClosed(e: WindowEvent?) {
                        pollTimer.stop()
                    }
                },
            )
        }

        return try {
            resultFuture.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            null
        } finally {
            disposing.set(true)
            SwingUtilities.invokeLater {
                runCatching { browserRef.get()?.close(true) }
                runCatching { client.dispose() }
                runCatching { frameRef.get()?.dispose() }
            }
        }
    }

    private fun syncCookiesForHost(targetUrl: String, host: String): List<CefCookie> {
        val manager = CefCookieManager.getGlobalManager() ?: return emptyList()
        val collected = ArrayList<CefCookie>()
        val latch = CountDownLatch(1)
        val baseDomain = host.split('.').takeLast(2).joinToString(".")

        val visited = manager.visitAllCookies(
            object : CefCookieVisitor {
                override fun visit(
                    cookie: CefCookie,
                    count: Int,
                    total: Int,
                    delete: BoolRef?,
                ): Boolean {
                    val cookieDomain = cookie.domain.trimStart('.').lowercase()
                    if (host.equals(cookieDomain, ignoreCase = true) ||
                        host.lowercase().endsWith(".$cookieDomain") ||
                        cookieDomain == baseDomain.lowercase()
                    ) {
                        synchronized(collected) {
                            collected += cookie
                        }
                    }
                    if (count + 1 >= total) {
                        latch.countDown()
                    }
                    return true
                }
            },
        )
        if (visited) {
            latch.await(400, TimeUnit.MILLISECONDS)
        }

        val androidCookieManager = CookieManager.getInstance()
        val parsedUrl = targetUrl.toHttpUrlOrNull()
        val scheme = parsedUrl?.scheme ?: "https"
        val normalizedTargetUrl = "$scheme://$host/"

        for (c in collected) {
            val headerValue = buildString {
                append("${c.name}=${c.value}")
                if (c.domain.isNotBlank()) append("; Domain=${c.domain}")
                append("; Path=${c.path.ifBlank { "/" }}")
                if (c.secure) append("; Secure")
                if (c.httponly) append("; HttpOnly")
            }
            androidCookieManager.setCookie(normalizedTargetUrl, headerValue)
        }
        return collected
    }

    companion object {
        private const val FALLBACK_WIN_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36"
    }
}

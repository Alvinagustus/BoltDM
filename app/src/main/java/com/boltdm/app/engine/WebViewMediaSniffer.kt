package com.boltdm.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class SniffedMedia(
    val mediaUrl: String,
    val pageTitle: String?,
    val referer: String,
    val cookies: String?,
    val isHls: Boolean,
    val isAudio: Boolean,
    val score: Int
)

/**
 * Multi-threaded off-screen Chromium WebView media sniffer.
 * Loads any webpage, triggers lazy video players, and intercepts network & DOM requests
 * for .m3u8, .mp4, .webm, .mkv, .mp3, .m4a streams along with Referer & Cookie headers.
 */
class WebViewMediaSniffer(private val context: Context) {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(
        pageUrl: String,
        timeoutMs: Long = 18_000L
    ): SniffedMedia? = withContext(Dispatchers.Main.immediate) {
        val candidates = CopyOnWriteArrayList<SniffedMedia>()
        val highConfidenceSignal = CompletableDeferred<Unit>()
        var capturedTitle: String? = null
        var webView: WebView? = null

        fun recordCandidate(rawUrl: String?, reqReferer: String?, mimeHint: String? = null) {
            if (rawUrl.isNullOrBlank()) return
            val score = scoreMediaUrl(rawUrl, mimeHint)
            if (score <= 0) return

            val lower = rawUrl.lowercase(Locale.US)
            val isHls = lower.contains(".m3u8") || mimeHint?.contains("mpegurl", ignoreCase = true) == true
            val isAudio = !isHls && isAudioUrl(lower, mimeHint)
            val cookies = runCatching {
                CookieManager.getInstance().getCookie(rawUrl)
                    ?: CookieManager.getInstance().getCookie(pageUrl)
            }.getOrNull()

            val candidate = SniffedMedia(
                mediaUrl = rawUrl,
                pageTitle = capturedTitle,
                referer = reqReferer?.takeIf { it.isNotBlank() } ?: pageUrl,
                cookies = cookies,
                isHls = isHls,
                isAudio = isAudio,
                score = score
            )
            if (candidates.none { it.mediaUrl == rawUrl }) {
                candidates += candidate
                if (score >= 80 && !highConfidenceSignal.isCompleted) {
                    highConfidenceSignal.complete(Unit)
                }
            }
        }

        if (!UrlClassifier.isValidHttpUrl(pageUrl)) return@withContext null

        try {
            val wv = WebView(context.applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.safeBrowsingEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.userAgentString = MOBILE_UA
                settings.loadsImagesAutomatically = false
                settings.blockNetworkImage = true
            }
            webView = wv

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

            wv.addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onMediaFound(url: String?, title: String?) {
                        if (!title.isNullOrBlank() && capturedTitle.isNullOrBlank()) {
                            capturedTitle = title
                        }
                        recordCandidate(url, pageUrl)
                    }
                },
                "BoltSniffer"
            )

            wv.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val scheme = request?.url?.scheme?.lowercase(Locale.US)
                    // Block file://, content://, intent://, javascript: and other unsafe schemes
                    return scheme != "http" && scheme != "https"
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val reqUrl = request?.url?.toString()
                    val accept = request?.requestHeaders?.get("Accept")
                    val referer = request?.requestHeaders?.get("Referer") ?: pageUrl
                    if (reqUrl != null) {
                        recordCandidate(reqUrl, referer, accept)
                    }
                    return null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.title?.takeIf { it.isNotBlank() }?.let { capturedTitle = it }
                    view?.evaluateJavascript(DOM_SNIFF_JS, null)
                }
            }

            wv.loadUrl(pageUrl)

            // Wait for either a high-confidence stream (plus a brief grace window for master playlist)
            // or until timeoutMs elapses while probing DOM periodically.
            withTimeoutOrNull(timeoutMs) {
                val poller = launch {
                    delay(3500L)
                    wv.evaluateJavascript(DOM_SNIFF_JS, null)
                    delay(4000L)
                    wv.evaluateJavascript(DOM_SNIFF_JS, null)
                }
                highConfidenceSignal.await()
                delay(1800L) // Brief grace window to catch master.m3u8 or higher-res stream
                poller.cancel()
            }

            candidates
                .maxByOrNull { it.score }
                ?.copy(pageTitle = capturedTitle ?: candidates.firstOrNull()?.pageTitle)
        } catch (_: Exception) {
            candidates.maxByOrNull { it.score }
        } finally {
            webView?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
        }
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val BLOCKED_AD_TOKENS = listOf(
            "doubleclick.net", "googlesyndication", "google-analytics", "googletagmanager",
            "adservice", "adsystem", "facebook.com/tr", "/ads/", "vast.xml", "vpaid",
            "sprite", "thumbnail", "thumb_", "poster", ".jpg", ".jpeg", ".png", ".webp",
            ".gif", ".svg", ".css", ".woff", ".ttf", ".ico", "analytics", "telemetry", "beacon"
        )

        private val VIDEO_EXT_PATTERN = Regex("""\.(mp4|webm|mkv|mov|m4v|flv)(\?|$|#)""", RegexOption.IGNORE_CASE)
        private val AUDIO_EXT_PATTERN = Regex("""\.(mp3|m4a|aac|ogg|opus|flac|wav)(\?|$|#)""", RegexOption.IGNORE_CASE)

        /**
         * Scores a candidate URL for how likely it is to be the main video/audio stream.
         * Returns <= 0 if the URL should be ignored.
         */
        fun scoreMediaUrl(rawUrl: String, mimeHint: String? = null): Int {
            val lower = rawUrl.lowercase(Locale.US).trim()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return 0
            if (BLOCKED_AD_TOKENS.any { lower.contains(it) }) return 0

            val mime = mimeHint?.lowercase(Locale.US).orEmpty()

            // Master HLS playlist is top priority (contains all quality variants)
            if (lower.contains(".m3u8") || mime.contains("mpegurl")) {
                return when {
                    lower.contains("master") || lower.contains("playlist") || lower.contains("index") -> 100
                    else -> 90
                }
            }

            // Direct video file
            if (VIDEO_EXT_PATTERN.containsMatchIn(lower) || mime.startsWith("video/")) {
                return when {
                    lower.contains("1080") || lower.contains("hd") -> 95
                    lower.contains("720") -> 88
                    lower.contains("preview") || lower.contains("teaser") -> 40
                    else -> 85
                }
            }

            // Direct audio file
            if (AUDIO_EXT_PATTERN.containsMatchIn(lower) || mime.startsWith("audio/")) {
                return 70
            }

            // Common streaming endpoints without explicit file extension
            if ((lower.contains("/videoplayback") || lower.contains("mime=video") || lower.contains("type=video")) &&
                !lower.contains("range=")
            ) {
                return 80
            }

            return 0
        }

        private fun isAudioUrl(lowerUrl: String, mimeHint: String?): Boolean {
            val mime = mimeHint?.lowercase(Locale.US).orEmpty()
            return AUDIO_EXT_PATTERN.containsMatchIn(lowerUrl) || mime.startsWith("audio/")
        }

        private val DOM_SNIFF_JS = """
            (function() {
              try {
                var title = document.title || '';
                function report(u) {
                  if (u && typeof u === 'string' && u.indexOf('http') === 0) {
                    BoltSniffer.onMediaFound(u, title);
                  }
                }
                document.querySelectorAll('video, audio').forEach(function(el) {
                  report(el.currentSrc || el.src);
                  el.querySelectorAll('source').forEach(function(s) { report(s.src); });
                  try { el.muted = true; el.play(); } catch(e) {}
                });
                // Trigger common lazy play buttons on embedded video players
                var playSelectors = [
                  '.vjs-big-play-button', '.plyr__control--overlaid', '.jw-icon-display',
                  'button[aria-label*="Play" i]', '.play-button', '.btn-play'
                ];
                playSelectors.forEach(function(sel) {
                  var btn = document.querySelector(sel);
                  if (btn) { try { btn.click(); } catch(e) {} }
                });
                if (window.performance && performance.getEntriesByType) {
                  performance.getEntriesByType('resource').forEach(function(r) {
                    if (r.name && (r.name.indexOf('.m3u8') !== -1 || r.name.indexOf('.mp4') !== -1)) {
                      report(r.name);
                    }
                  });
                }
              } catch(e) {}
            })();
        """.trimIndent()
    }
}

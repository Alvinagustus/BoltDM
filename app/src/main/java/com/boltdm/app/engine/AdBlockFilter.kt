package com.boltdm.app.engine

import java.net.URI
import java.util.Locale

/**
 * Lightweight, zero-allocation host/path Ad & Popunder Blocker + passive downloadable media/file detector
 * for BoltDM's built-in Ad-Blocking Browser.
 */
object AdBlockFilter {

    private val BLOCKED_DOMAINS: Set<String> = hashSetOf(
        // Major ad networks & trackers
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "googletagservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "ads.google.com",
        "google-analytics.com",
        "googletagmanager.com",
        "amazon-adsystem.com",
        "adnxs.com",
        "adsrvr.org",
        "advertising.com",
        "adcolony.com",
        "adroll.com",
        "adform.net",
        "admob.com",
        "applovin.com",
        "criteo.com",
        "criteo.net",
        "casalemedia.com",
        "contextweb.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "indexww.com",
        "smartadserver.com",
        "yieldmo.com",
        "sharethrough.com",
        "triplelift.com",
        "33across.com",
        "lijit.com",
        "sovrn.com",
        "bidswitch.net",
        "spotxchange.com",
        "teads.tv",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "revcontent.com",
        "zemanta.com",
        "zergnet.com",
        "scorecardresearch.com",
        "quantserve.com",
        "hotjar.com",
        "mixpanel.com",
        "clarity.ms",
        "facebook.net",
        "connect.facebook.net",
        "ads-twitter.com",
        "analytics.tiktok.com",

        // File-hoster popunders, redirects & interstitial ad networks
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "propellerclick.com",
        "monetag.com",
        "alwingulla.com",
        "glizauvo.net",
        "onclkds.com",
        "adsterra.com",
        "highperformanceformat.com",
        "profitablecpmrate.com",
        "topcreativeformat.com",
        "effectivegatecpm.com",
        "exoclick.com",
        "exosrv.com",
        "realsrv.com",
        "juicyads.com",
        "trafficjunky.net",
        "trafficstars.com",
        "hilltopads.net",
        "hilltopads.com",
        "admaven.com",
        "dolohen.com",
        "clickadu.com",
        "clickaine.com",
        "galaksion.com",
        "bidvertiser.com",
        "adcash.com",
        "acscdn.com",
        "adskeeper.com",
        "adskeeper.co.uk",
        "a-ads.com",
        "coinzilla.com",
        "mellowads.com",
        "ero-advertising.com",
        "plugrush.com",
        "pushame.com",
        "pushwoosh.com",
        "onesignal.com",
        "izooto.com",
        "richpush.co",
        "richads.com",
        "evadav.com",
        "zeropark.com",
        "shorte.st",
        "adf.ly",
        "ouo.io",
        "ouo.press",
        "shrinkme.io",
        "exe.io",
        "bc.vc",
        "linkvertise.com"
    )

    private val BLOCKED_PATH_TOKENS = listOf(
        "/pagead/",
        "/popunder",
        "/adserver",
        "/adservice",
        "/prebid",
        "/vast.xml",
        "/vpaid",
        "/ads.js",
        "/adframe",
        "/doubleclick/"
    )

    private val SNIFFABLE_EXTENSIONS = setOf(
        "m3u8", "mp4", "mkv", "webm", "mov", "avi",
        "mp3", "flac", "m4a", "wav", "ogg", "opus",
        "zip", "rar", "7z", "tar", "gz", "apk", "pdf", "iso"
    )

    fun isBlockedAdUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
        if (matchesBlockedHost(host)) return true

        val path = uri.path?.lowercase(Locale.US).orEmpty()
        return BLOCKED_PATH_TOKENS.any { path.contains(it) }
    }

    private fun matchesBlockedHost(host: String): Boolean {
        if (host in BLOCKED_DOMAINS) return true
        var dotIdx = host.indexOf('.')
        while (dotIdx > 0 && dotIdx < host.length - 1) {
            val parent = host.substring(dotIdx + 1)
            if (parent in BLOCKED_DOMAINS) return true
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return false
    }

    fun isSniffableDownloadUrl(url: String?): Boolean {
        if (url.isNullOrBlank() || isBlockedAdUrl(url)) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return false

        val path = uri.path?.lowercase(Locale.US).orEmpty()
        if (path.contains("/download/web/")) return true // Direct file-hoster CDN stream (e.g. GoFile)

        val fileSegment = path.substringAfterLast('/', "")
        val ext = fileSegment.substringAfterLast('.', "")
        if (ext.isBlank() || ext == fileSegment) return false
        return ext in SNIFFABLE_EXTENSIONS
    }

    /**
     * Normalizes user input in the browser address bar:
     * - Full http/https URL -> returned directly
     * - Domain-like text (e.g. "gofile.io/d/abc") -> prepends "https://"
     * - Plain search keywords -> DuckDuckGo search URL
     */
    fun normalizeAddressInput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return "https://duckduckgo.com"
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val looksLikeDomain = !trimmed.contains(' ') && trimmed.contains('.')
        return if (looksLikeDomain) {
            "https://$trimmed"
        } else {
            val encoded = java.net.URLEncoder.encode(trimmed, "UTF-8")
            "https://duckduckgo.com/?q=$encoded"
        }
    }
}

package com.boltdm.app.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

data class GoFileEntry(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val directUrl: String,
    val mimeType: String?,
    val cookie: String,
    val referer: String
)

/**
 * Direct resolver for public GoFile folder/file links (https://gofile.io/d/<contentId>):
 * 1. Requests a guest account token from GoFile's public API.
 * 2. Resolves the current website token (wt) with a fallback to GoFile's config script.
 * 3. Lists all downloadable files inside the folder with their direct CDN links and session cookie
 *    so BoltDM can download them directly at full multi-threaded speed.
 */
object GoFileResolver {

    private const val DEFAULT_WT = "4fd6sg89d7s6"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun isGoFileUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { URI(url.trim()).host?.lowercase(Locale.US) }.getOrNull().orEmpty()
        return (host == "gofile.io" || host.endsWith(".gofile.io")) && extractContentId(url) != null
    }

    fun extractContentId(url: String): String? {
        return Regex("""/d/([A-Za-z0-9_-]{4,32})""").find(url)?.groupValues?.getOrNull(1)
    }

    suspend fun resolve(url: String): List<GoFileEntry> = withContext(Dispatchers.IO) {
        val contentId = extractContentId(url) ?: return@withContext emptyList()
        val token = createGuestToken() ?: return@withContext emptyList()

        // Try default wt first; if GoFile rotated wt, scrape current wt from their public config.js
        val rawJson = fetchContentsJson(contentId, token, DEFAULT_WT)
            ?: fetchDynamicWebsiteToken()?.let { wt -> fetchContentsJson(contentId, token, wt) }
            ?: return@withContext emptyList()

        parseContentsResponse(
            jsonText = rawJson,
            cookie = "accountToken=$token",
            referer = "https://gofile.io/"
        )
    }

    private fun createGuestToken(): String? = runCatching {
        val conn = (URL("https://api.gofile.io/accounts").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
            doOutput = true
        }
        try {
            conn.outputStream.use { /* empty POST body */ }
            if (conn.responseCode !in 200..299) return@runCatching null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optString("status") == "ok") {
                json.optJSONObject("data")?.optString("token")?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun fetchDynamicWebsiteToken(): String? = runCatching {
        val conn = (URL("https://gofile.io/dist/js/config.js").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val js = conn.inputStream.bufferedReader().use { it.readText() }
            Regex("""wt["']?\s*[:=]\s*["']([A-Za-z0-9]{8,24})["']""")
                .find(js)?.groupValues?.getOrNull(1)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun fetchContentsJson(contentId: String, token: String, wt: String): String? = runCatching {
        val endpoint = "https://api.gofile.io/contents/$contentId?wt=$wt&cache=true"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 12_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Website-Token", wt)
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val status = JSONObject(body).optString("status")
            if (status == "ok") body else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    internal fun parseContentsResponse(
        jsonText: String,
        cookie: String,
        referer: String
    ): List<GoFileEntry> {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        if (root.optString("status") != "ok") return emptyList()
        val data = root.optJSONObject("data") ?: return emptyList()
        val children = data.optJSONObject("children") ?: return emptyList()

        val result = mutableListOf<GoFileEntry>()
        val keys = children.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val item = children.optJSONObject(key) ?: continue
            if (item.optString("type") != "file") continue
            val link = item.optString("link").trim()
            val name = item.optString("name").trim()
            if (!UrlClassifier.isValidHttpUrl(link) || name.isBlank()) continue
            result += GoFileEntry(
                id = item.optString("id").ifBlank { key },
                name = UrlClassifier.sanitizeFileName(name),
                sizeBytes = item.optLong("size", -1L),
                directUrl = link,
                mimeType = item.optString("mimetype").takeIf { it.isNotBlank() },
                cookie = cookie,
                referer = referer
            )
        }
        return result.sortedBy { it.name.lowercase(Locale.US) }
    }
}

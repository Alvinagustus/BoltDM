package com.boltdm.app.engine

import android.content.Context
import com.boltdm.app.data.model.VideoQualityPreset
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class SocialDownloadResult(
    val outputFile: File,
    val title: String
)

private data class YtStrategy(
    val label: String,
    val extractorArgs: String? = null,
    val formatOverride: String? = null,
    val embedThumbnail: Boolean = true
)

/**
 * Wrapper around youtubedl-android (yt-dlp + bundled FFmpeg) for YouTube, YouTube Music,
 * SoundCloud, Spotify (track resolution), Bandcamp, Mixcloud, ok.ru, TikTok, Instagram,
 * X/Twitter, Facebook, Vimeo, Reddit, and 1000+ other sites.
 *
 * Features:
 * - Auto-updates bundled yt-dlp on first use (and every 24h) so extractors stay current.
 * - Resolves public Spotify track links via oEmbed/OpenGraph metadata and downloads matching audio.
 * - Embeds ID3 metadata & cover art thumbnails into downloaded MP3 tracks.
 * - Multi-strategy YouTube player_client fallback chain (default -> android_vr -> android/tv -> progressive).
 * - Clean error extraction that filters out WARNING noise.
 */
class SocialMediaEngine(private val context: Context) {

    private val initMutex = Mutex()
    private val updateMutex = Mutex()

    @Volatile
    private var initialized = false

    private val prefs by lazy {
        context.getSharedPreferences("boltdm_ytdlp_prefs", Context.MODE_PRIVATE)
    }

    suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            withContext(Dispatchers.IO) {
                YoutubeDL.getInstance().init(context)
                runCatching { FFmpeg.getInstance().init(context) }
                initialized = true
            }
        }
    }

    /**
     * Automatically updates yt-dlp if it has never been updated or >24 hours have passed,
     * replacing the older bundled snapshot inside youtubedl-android.
     */
    suspend fun ensureUpToDate(onStatus: (String) -> Unit = {}) {
        ensureInitialized()
        val lastCheck = prefs.getLong(KEY_LAST_UPDATE_MS, 0L)
        val now = System.currentTimeMillis()
        if (now - lastCheck < UPDATE_INTERVAL_MS) return

        updateMutex.withLock {
            val recheck = prefs.getLong(KEY_LAST_UPDATE_MS, 0L)
            if (System.currentTimeMillis() - recheck < UPDATE_INTERVAL_MS) return

            onStatus("Updating media extractor (first-time setup)…")
            withContext(Dispatchers.IO) {
                val updated = runCatching {
                    YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._NIGHTLY)
                }.recoverCatching {
                    YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
                }.isSuccess

                if (updated) {
                    prefs.edit().putLong(KEY_LAST_UPDATE_MS, System.currentTimeMillis()).apply()
                }
            }
        }
    }

    suspend fun updateYtDlp(): String = withContext(Dispatchers.IO) {
        ensureInitialized()
        val status = runCatching {
            YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._NIGHTLY)
        }.recoverCatching {
            YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
        }.getOrThrow()
        prefs.edit().putLong(KEY_LAST_UPDATE_MS, System.currentTimeMillis()).apply()
        status?.name ?: "UP_TO_DATE"
    }

    suspend fun download(
        downloadId: Long,
        url: String,
        workDir: File,
        qualityPreset: VideoQualityPreset,
        threadCount: Int,
        onStatus: (String) -> Unit = {},
        onProgress: (percent: Float, etaSeconds: Long, line: String) -> Unit
    ): SocialDownloadResult = withContext(Dispatchers.IO) {
        if (!UrlClassifier.isValidHttpUrl(url)) {
            throw IOException("Only valid http:// or https:// URLs are allowed")
        }
        ensureUpToDate(onStatus)
        workDir.mkdirs()

        // Resolve public Spotify track links via exact cross-platform match (ISRC) or Artist + Title metadata
        val effectiveTarget: String
        val effectivePreset: VideoQualityPreset
        val resolvedTrack: ResolvedTrackTarget?
        if (UrlClassifier.isSpotifyUrl(url)) {
            onStatus("Resolving exact track match…")
            resolvedTrack = resolveSpotifyTarget(url)
                ?: throw IOException("Could not resolve track metadata. Make sure it is a public track link.")
            if (resolvedTrack.directUrl != null) {
                onStatus("Matched track: ${resolvedTrack.displayLabel}")
                effectiveTarget = resolvedTrack.directUrl
            } else {
                onStatus("Searching audio: ${resolvedTrack.displayLabel}")
                effectiveTarget = "ytsearch1:${resolvedTrack.searchQuery} topic"
            }
            effectivePreset = if (qualityPreset.isAudioOnly) qualityPreset else VideoQualityPreset.AUDIO_BEST_ORIGINAL
        } else {
            resolvedTrack = null
            effectiveTarget = url
            effectivePreset = qualityPreset
        }

        val isYouTubeLike = UrlClassifier.isYouTubeUrl(effectiveTarget) || effectiveTarget.startsWith("ytsearch1:")

        val strategies = if (isYouTubeLike) {
            listOf(
                YtStrategy(label = "YouTube default", embedThumbnail = true),
                YtStrategy(
                    label = "YouTube Android VR",
                    extractorArgs = "youtube:player_client=android_vr",
                    embedThumbnail = true
                ),
                YtStrategy(
                    label = "YouTube Android/TV",
                    extractorArgs = "youtube:player_client=android,tv_simply,web",
                    embedThumbnail = false
                ),
                YtStrategy(
                    label = "YouTube compatible fallback",
                    extractorArgs = "youtube:player_client=android_vr,android,web",
                    formatOverride = if (effectivePreset.isAudioOnly) {
                        "bestaudio/best"
                    } else {
                        "best[ext=mp4]/18/best"
                    },
                    embedThumbnail = false
                )
            )
        } else {
            listOf(
                YtStrategy(label = "Default", embedThumbnail = true),
                YtStrategy(
                    label = "Fallback best format",
                    formatOverride = if (effectivePreset.isAudioOnly) {
                        "bestaudio/best"
                    } else {
                        "best"
                    },
                    embedThumbnail = false
                )
            )
        }

        var lastError: Throwable? = null

        for ((index, strategy) in strategies.withIndex()) {
            try {
                if (index > 0) {
                    onStatus("Retrying (${strategy.label})…")
                }
                return@withContext executeOnce(
                    downloadId = downloadId,
                    target = effectiveTarget,
                    workDir = workDir,
                    qualityPreset = effectivePreset,
                    threadCount = threadCount,
                    strategy = strategy,
                    resolvedTrack = resolvedTrack,
                    onProgress = onProgress
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                // If user explicitly canceled process, don't retry
                if (e.message?.contains("cancel", ignoreCase = true) == true ||
                    e.message?.contains("destroy", ignoreCase = true) == true
                ) {
                    throw e
                }
            }
        }

        val cleanMessage = extractReadableError(lastError?.message)
        throw IOException(cleanMessage, lastError)
    }

    private fun executeOnce(
        downloadId: Long,
        target: String,
        workDir: File,
        qualityPreset: VideoQualityPreset,
        threadCount: Int,
        strategy: YtStrategy,
        resolvedTrack: ResolvedTrackTarget?,
        onProgress: (percent: Float, etaSeconds: Long, line: String) -> Unit
    ): SocialDownloadResult {
        val processId = processIdFor(downloadId)
        val formatSpec = strategy.formatOverride ?: qualityPreset.ytDlpFormat

        val request = YoutubeDLRequest(target).apply {
            addOption("--no-mtime")
            addOption("--no-warnings")
            addOption("--continue")
            addOption("--no-playlist")
            addOption("--concurrent-fragments", threadCount.coerceIn(1, 8).toString())
            addOption("-f", formatSpec)

            if (!strategy.extractorArgs.isNullOrBlank()) {
                addOption("--extractor-args", strategy.extractorArgs)
            }

            if (qualityPreset.isAudioOnly) {
                addOption("-x")
                val targetAudioFormat = when (qualityPreset) {
                    VideoQualityPreset.AUDIO_LOSSLESS -> "flac"
                    VideoQualityPreset.AUDIO_BEST_ORIGINAL -> "best"
                    else -> "mp3"
                }
                addOption("--audio-format", targetAudioFormat)
                addOption("--audio-quality", "0")
                addOption("--embed-metadata")
                if (strategy.embedThumbnail) {
                    addOption("--embed-thumbnail")
                }
                // Override file tags with the real track's Title & Artist instead of video uploader names
                if (resolvedTrack != null) {
                    val cleanTitle = resolvedTrack.title
                        ?.replace("\"", "'")
                        ?.replace("\\", "")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                    val cleanArtist = resolvedTrack.artist
                        ?.replace("\"", "'")
                        ?.replace("\\", "")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                    val metaArgs = buildString {
                        if (cleanTitle != null) append(" -metadata \"title=$cleanTitle\"")
                        if (cleanArtist != null) append(" -metadata \"artist=$cleanArtist\" -metadata \"album_artist=$cleanArtist\"")
                    }.trim()
                    if (metaArgs.isNotEmpty()) {
                        addOption("--postprocessor-args", "Metadata+ffmpeg:$metaArgs")
                    }
                }
            } else {
                addOption("--merge-output-format", "mp4")
            }

            val outputTemplate = if (resolvedTrack != null && !resolvedTrack.title.isNullOrBlank()) {
                val baseName = if (!resolvedTrack.artist.isNullOrBlank()) {
                    UrlClassifier.sanitizeFileName("${resolvedTrack.artist} - ${resolvedTrack.title}")
                } else {
                    UrlClassifier.sanitizeFileName(resolvedTrack.title)
                }
                "$baseName.%(ext)s"
            } else {
                "%(title).120s.%(ext)s"
            }
            addOption("-o", File(workDir, outputTemplate).absolutePath)
        }

        YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
            onProgress(
                progress.coerceIn(0f, 100f),
                etaInSeconds,
                line.orEmpty()
            )
        }

        val resultFile = workDir.listFiles()
            ?.filter {
                it.isFile &&
                    !it.name.endsWith(".part") &&
                    !it.name.endsWith(".ytdl") &&
                    !it.name.endsWith(".temp") &&
                    !it.name.endsWith(".webp") &&
                    !it.name.endsWith(".jpg") &&
                    !it.name.endsWith(".png")
            }
            ?.maxByOrNull { it.lastModified() }
            ?: throw IOException("Extractor finished but no output file was produced")

        return SocialDownloadResult(
            outputFile = resultFile,
            title = resultFile.name
        )
    }

    internal data class ResolvedTrackTarget(
        val directUrl: String? = null,
        val searchQuery: String? = null,
        val title: String? = null,
        val artist: String? = null,
        val displayLabel: String
    )

    /**
     * 3-stage exact track resolver:
     * 1. Odesli/Songlink API (ISRC-matched direct YouTube Music / YouTube / SoundCloud URL).
     * 2. Embed page __NEXT_DATA__ structured JSON (exact Artist + Track Title).
     * 3. Canonical HTML page (<title> + order-independent OpenGraph meta tags).
     */
    private fun resolveSpotifyTarget(rawUrl: String): ResolvedTrackTarget? {
        val cleanUrl = cleanSpotifyTrackUrl(rawUrl)

        // Stage 1: Exact cross-platform ISRC match via Odesli/Songlink public API
        runCatching {
            val encoded = URLEncoder.encode(cleanUrl, StandardCharsets.UTF_8.name())
            val songLinkJson = fetchUrlText("https://api.song.link/v1-alpha.1/links?url=$encoded")
            if (!songLinkJson.isNullOrBlank()) {
                val parsed = parseSongLinkResponse(songLinkJson)
                if (parsed != null) return parsed
            }
        }

        // Stage 2: Embed page structured __NEXT_DATA__ JSON (always includes exact artist + title)
        val trackId = extractSpotifyTrackId(cleanUrl)
        if (trackId != null) {
            runCatching {
                val embedHtml = fetchUrlText("https://open.spotify.com/embed/track/$trackId")
                if (!embedHtml.isNullOrBlank()) {
                    val query = parseEmbedNextDataQuery(embedHtml)
                    if (!query.isNullOrBlank()) {
                        val (artist, title) = splitArtistTitle(query)
                        return ResolvedTrackTarget(
                            searchQuery = query,
                            title = title,
                            artist = artist,
                            displayLabel = query
                        )
                    }
                }
            }
        }

        // Stage 3: Public track page HTML (<title> and order-independent og:title / og:description)
        runCatching {
            val html = fetchUrlText(cleanUrl)
            if (!html.isNullOrBlank()) {
                val query = parseTrackPageHtmlQuery(html)
                if (!query.isNullOrBlank()) {
                    val (artist, title) = splitArtistTitle(query)
                    return ResolvedTrackTarget(
                        searchQuery = query,
                        title = title,
                        artist = artist,
                        displayLabel = query
                    )
                }
            }
        }

        return null
    }

    private fun fetchUrlText(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            )
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { reader ->
                    val sb = StringBuilder()
                    val buf = CharArray(8192)
                    var total = 0
                    while (total < 262_144) {
                        val read = reader.read(buf)
                        if (read <= 0) break
                        sb.append(buf, 0, read)
                        total += read
                    }
                    sb.toString().takeIf { it.isNotBlank() }
                }
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    fun cancel(downloadId: Long) {
        runCatching {
            YoutubeDL.getInstance().destroyProcessById(processIdFor(downloadId))
        }
    }

    private fun processIdFor(downloadId: Long): String = "boltdm_ytdlp_$downloadId"

    companion object {
        private const val KEY_LAST_UPDATE_MS = "last_ytdlp_update_ms"
        private const val UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L // 24 hours

        internal fun splitArtistTitle(query: String): Pair<String?, String> {
            val idx = query.indexOf(" - ")
            return if (idx > 0) {
                query.substring(0, idx).trim().takeIf { it.isNotBlank() } to query.substring(idx + 3).trim()
            } else {
                null to query.trim()
            }
        }

        internal fun cleanSpotifyTrackUrl(rawUrl: String): String {
            val id = extractSpotifyTrackId(rawUrl)
            return if (id != null) "https://open.spotify.com/track/$id" else rawUrl.substringBefore('?')
        }

        internal fun extractSpotifyTrackId(url: String): String? {
            return Regex("""/track/([A-Za-z0-9]{16,32})""").find(url)?.groupValues?.getOrNull(1)
        }

        internal fun parseSongLinkResponse(jsonText: String): ResolvedTrackTarget? {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
            val links = root.optJSONObject("linksByPlatform")
            val entities = root.optJSONObject("entitiesByUniqueId")

            // Prefer the canonical Spotify entity's title & artistName (exact original metadata)
            var resolvedTitle: String? = null
            var resolvedArtist: String? = null
            if (entities != null) {
                val primaryKey = root.optString("entityUniqueId").takeIf { it.isNotBlank() }
                val orderedKeys = buildList {
                    if (primaryKey != null) add(primaryKey)
                    val keys = entities.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k != primaryKey) add(k)
                    }
                }
                for (key in orderedKeys) {
                    val entity = entities.optJSONObject(key) ?: continue
                    val title = entity.optString("title").trim()
                    val artist = entity.optString("artistName").trim()
                    if (title.isNotBlank() && artist.isNotBlank()) {
                        resolvedTitle = title
                        resolvedArtist = artist
                        break
                    }
                }
            }
            val label = if (!resolvedArtist.isNullOrBlank() && !resolvedTitle.isNullOrBlank()) {
                "$resolvedArtist - $resolvedTitle"
            } else {
                resolvedTitle
            }

            // Prefer official YouTube Music -> YouTube -> SoundCloud direct URL
            val directUrl = listOf("youtubeMusic", "youtube", "soundcloud")
                .firstNotNullOfOrNull { platform ->
                    links?.optJSONObject(platform)?.optString("url")?.takeIf { it.startsWith("http") }
                }

            if (directUrl != null) {
                return ResolvedTrackTarget(
                    directUrl = directUrl,
                    searchQuery = label,
                    title = resolvedTitle,
                    artist = resolvedArtist,
                    displayLabel = label ?: "Matched audio"
                )
            }
            if (!label.isNullOrBlank()) {
                return ResolvedTrackTarget(
                    directUrl = null,
                    searchQuery = label,
                    title = resolvedTitle,
                    artist = resolvedArtist,
                    displayLabel = label
                )
            }
            return null
        }

        internal fun parseEmbedNextDataQuery(embedHtml: String): String? {
            val scriptMatch = Regex(
                """<script[^>]+id=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).find(embedHtml)?.groupValues?.getOrNull(1) ?: return null

            val root = runCatching { JSONObject(scriptMatch) }.getOrNull() ?: return null
            val entity = root.optJSONObject("props")
                ?.optJSONObject("pageProps")
                ?.optJSONObject("state")
                ?.optJSONObject("data")
                ?.optJSONObject("entity")
                ?: return null

            val title = entity.optString("name").ifBlank { entity.optString("title") }.trim()
            val artistsArr = entity.optJSONArray("artists")
            val artists = buildList {
                if (artistsArr != null) {
                    for (i in 0 until artistsArr.length()) {
                        val name = artistsArr.optJSONObject(i)?.optString("name")?.trim()
                        if (!name.isNullOrBlank()) add(name)
                    }
                }
            }
            val artistStr = artists.joinToString(", ").ifBlank { entity.optString("subtitle").trim() }
            return when {
                title.isNotBlank() && artistStr.isNotBlank() -> "$artistStr - $title"
                title.isNotBlank() -> title
                else -> null
            }
        }

        internal fun parseTrackPageHtmlQuery(html: String): String? {
            // 1. Check <title> first because it reliably carries both track AND artist:
            //    "Be Alright - song and lyrics by IVE | Spotify"
            val titleTag = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.let(::decodeHtmlEntities)
            if (!titleTag.isNullOrBlank()) {
                val cleaned = titleTag
                    .replace(Regex("""\s*\|\s*Spotify\s*$""", RegexOption.IGNORE_CASE), "")
                    .trim()
                val byMatch = Regex(
                    """^(.+?)\s*-\s*(?:song and lyrics by|song by|Single by|EP by|Album by|by)\s+(.+)$""",
                    RegexOption.IGNORE_CASE
                ).find(cleaned)
                if (byMatch != null) {
                    val track = byMatch.groupValues[1].trim()
                    val artist = byMatch.groupValues[2].trim()
                    if (track.isNotBlank() && artist.isNotBlank()) {
                        return "$artist - $track"
                    }
                }
            }

            // 2. Fallback to order-independent OpenGraph meta tags
            val ogTitle = extractMetaContent(html, "og:title")
            val ogDesc = extractMetaContent(html, "og:description")
                ?: extractMetaContent(html, "music:musician_description")

            if (!ogTitle.isNullOrBlank()) {
                val artist = ogDesc
                    ?.substringAfter("on Spotify.", ogDesc)
                    ?.substringBefore("·")
                    ?.substringBefore("•")
                    ?.trim()
                    ?.takeIf {
                        it.isNotBlank() &&
                            !it.equals("Spotify", ignoreCase = true) &&
                            !it.equals(ogTitle, ignoreCase = true)
                    }
                return if (!artist.isNullOrBlank()) "$artist - $ogTitle" else ogTitle
            }
            return null
        }

        private fun extractMetaContent(html: String, key: String): String? {
            val escaped = Regex.escape(key)
            val patternA = Regex(
                """<meta[^>]+(?:property|name)=["']$escaped["'][^>]+content=["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            )
            val patternB = Regex(
                """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$escaped["']""",
                RegexOption.IGNORE_CASE
            )
            val raw = patternA.find(html)?.groupValues?.getOrNull(1)
                ?: patternB.find(html)?.groupValues?.getOrNull(1)
            return raw?.let(::decodeHtmlEntities)?.takeIf { it.isNotBlank() }
        }

        private fun decodeHtmlEntities(raw: String): String = raw
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()

        fun extractReadableError(raw: String?): String {
            if (raw.isNullOrBlank()) return "Media extraction failed"
            val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            val errorLine = lines.lastOrNull { it.startsWith("ERROR:", ignoreCase = true) }
            if (errorLine != null) {
                return errorLine.removePrefix("ERROR:").trim()
            }
            val nonWarning = lines.lastOrNull { !it.startsWith("WARNING:", ignoreCase = true) }
            return nonWarning ?: lines.last()
        }
    }
}

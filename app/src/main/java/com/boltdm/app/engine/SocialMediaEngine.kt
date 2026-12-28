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

        // Spotify public track link -> resolve Artist + Title and fetch matching audio stream
        val effectiveTarget: String
        val effectivePreset: VideoQualityPreset
        if (UrlClassifier.isSpotifyUrl(url)) {
            onStatus("Resolving Spotify track metadata…")
            val query = resolveSpotifyTrackQuery(url)
                ?: throw IOException("Could not read Spotify track title. Make sure it is a public track link.")
            onStatus("Searching audio: $query")
            effectiveTarget = "ytsearch1:$query official audio"
            effectivePreset = if (qualityPreset.isAudioOnly) qualityPreset else VideoQualityPreset.AUDIO_BEST_ORIGINAL
        } else {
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
            } else {
                addOption("--merge-output-format", "mp4")
            }

            addOption("-o", File(workDir, "%(title).120s.%(ext)s").absolutePath)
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

    /**
     * Resolves a public Spotify track URL into an "Artist - Title" query using
     * OpenGraph page metadata or Spotify's public oEmbed endpoint.
     */
    private fun resolveSpotifyTrackQuery(spotifyUrl: String): String? {
        // 1. Try public Spotify track HTML page (<title> / og:title / og:description)
        runCatching {
            val html = fetchUrlText(spotifyUrl)
            if (!html.isNullOrBlank()) {
                val ogTitle = Regex(
                    """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
                    RegexOption.IGNORE_CASE
                ).find(html)?.groupValues?.getOrNull(1)?.let(::decodeHtmlEntities)

                val ogDesc = Regex(
                    """<meta[^>]+property=["']og:description["'][^>]+content=["']([^"']+)["']""",
                    RegexOption.IGNORE_CASE
                ).find(html)?.groupValues?.getOrNull(1)?.let(::decodeHtmlEntities)

                if (!ogTitle.isNullOrBlank()) {
                    // og:description is usually "Artist · Song · 2024" or "Listen to X on Spotify. Artist · Song · 2024"
                    val artist = ogDesc
                        ?.substringAfter("on Spotify.", ogDesc)
                        ?.substringBefore("·")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() && !it.equals("Spotify", ignoreCase = true) }
                    return if (!artist.isNullOrBlank()) "$artist - $ogTitle" else ogTitle
                }

                val titleTag = Regex("""<title>([^<]+)</title>""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.getOrNull(1)?.let(::decodeHtmlEntities)
                if (!titleTag.isNullOrBlank()) {
                    val cleaned = titleTag
                        .replace(Regex("""\s*\|\s*Spotify\s*$""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""\s*-\s*song and lyrics by\s*""", RegexOption.IGNORE_CASE), " - ")
                        .replace(Regex("""\s*-\s*Single by\s*""", RegexOption.IGNORE_CASE), " - ")
                        .trim()
                    if (cleaned.isNotBlank() && !cleaned.equals("Spotify", ignoreCase = true)) {
                        return cleaned
                    }
                }
            }
        }

        // 2. Fallback to Spotify's official public oEmbed endpoint
        runCatching {
            val encoded = URLEncoder.encode(spotifyUrl, StandardCharsets.UTF_8.name())
            val jsonText = fetchUrlText("https://open.spotify.com/oembed?url=$encoded")
            if (!jsonText.isNullOrBlank()) {
                val title = JSONObject(jsonText).optString("title").trim()
                if (title.isNotBlank()) return title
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
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            )
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(65536)
                    val read = reader.read(buf)
                    if (read > 0) String(buf, 0, read) else null
                }
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun decodeHtmlEntities(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .trim()

    fun cancel(downloadId: Long) {
        runCatching {
            YoutubeDL.getInstance().destroyProcessById(processIdFor(downloadId))
        }
    }

    private fun processIdFor(downloadId: Long): String = "boltdm_ytdlp_$downloadId"

    companion object {
        private const val KEY_LAST_UPDATE_MS = "last_ytdlp_update_ms"
        private const val UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L // 24 hours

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

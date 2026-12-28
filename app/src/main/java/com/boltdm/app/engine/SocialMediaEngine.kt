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
import java.io.File
import java.io.IOException

data class SocialDownloadResult(
    val outputFile: File,
    val title: String
)

private data class YtStrategy(
    val label: String,
    val extractorArgs: String? = null,
    val formatOverride: String? = null
)

/**
 * Wrapper around youtubedl-android (yt-dlp + bundled FFmpeg) for YouTube, ok.ru, TikTok,
 * Instagram, X/Twitter, Facebook, Vimeo, Reddit, and 1000+ other sites.
 *
 * Features:
 * - Auto-updates bundled yt-dlp on first use (and every 24h) so YouTube extractors stay current.
 * - Multi-strategy YouTube player_client fallback chain (default -> android_vr -> android/tv -> progressive mp4).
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

            onStatus("Updating video extractor (first-time setup)…")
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

        val strategies = if (UrlClassifier.isYouTubeUrl(url)) {
            listOf(
                YtStrategy(label = "YouTube default"),
                YtStrategy(
                    label = "YouTube Android VR",
                    extractorArgs = "youtube:player_client=android_vr"
                ),
                YtStrategy(
                    label = "YouTube Android/TV",
                    extractorArgs = "youtube:player_client=android,tv_simply,web"
                ),
                YtStrategy(
                    label = "YouTube compatible MP4",
                    extractorArgs = "youtube:player_client=android_vr,android,web",
                    formatOverride = if (qualityPreset == VideoQualityPreset.AUDIO_ONLY) {
                        "bestaudio/best"
                    } else {
                        "best[ext=mp4]/18/best"
                    }
                )
            )
        } else {
            listOf(
                YtStrategy(label = "Default"),
                YtStrategy(
                    label = "Fallback best format",
                    formatOverride = if (qualityPreset == VideoQualityPreset.AUDIO_ONLY) {
                        "bestaudio/best"
                    } else {
                        "best"
                    }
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
                    url = url,
                    workDir = workDir,
                    qualityPreset = qualityPreset,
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
        url: String,
        workDir: File,
        qualityPreset: VideoQualityPreset,
        threadCount: Int,
        strategy: YtStrategy,
        onProgress: (percent: Float, etaSeconds: Long, line: String) -> Unit
    ): SocialDownloadResult {
        val processId = processIdFor(downloadId)
        val formatSpec = strategy.formatOverride ?: qualityPreset.ytDlpFormat

        val request = YoutubeDLRequest(url).apply {
            addOption("--no-mtime")
            addOption("--no-warnings")
            addOption("--continue")
            addOption("--no-playlist")
            addOption("--concurrent-fragments", threadCount.coerceIn(1, 8).toString())
            addOption("-f", formatSpec)

            if (!strategy.extractorArgs.isNullOrBlank()) {
                addOption("--extractor-args", strategy.extractorArgs)
            }

            if (qualityPreset == VideoQualityPreset.AUDIO_ONLY) {
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "0")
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
                    !it.name.endsWith(".temp")
            }
            ?.maxByOrNull { it.lastModified() }
            ?: throw IOException("yt-dlp finished but no output file was produced")

        return SocialDownloadResult(
            outputFile = resultFile,
            title = resultFile.name
        )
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

        fun extractReadableError(raw: String?): String {
            if (raw.isNullOrBlank()) return "Video extraction failed"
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

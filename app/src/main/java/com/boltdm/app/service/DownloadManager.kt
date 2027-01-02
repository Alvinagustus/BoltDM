package com.boltdm.app.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.boltdm.app.data.SettingsRepository
import com.boltdm.app.data.db.DownloadDao
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.db.DownloadWithSegments
import com.boltdm.app.data.db.SegmentEntity
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import com.boltdm.app.data.model.DownloadStatus
import com.boltdm.app.data.model.SegmentStatus
import com.boltdm.app.data.model.VideoQualityPreset
import com.boltdm.app.engine.DirectDownloadListener
import com.boltdm.app.engine.FilePublisher
import com.boltdm.app.engine.HlsDownloadListener
import com.boltdm.app.engine.HlsStreamEngine
import com.boltdm.app.engine.MultiThreadDirectEngine
import com.boltdm.app.engine.ProbeResult
import com.boltdm.app.engine.SocialMediaEngine
import com.boltdm.app.engine.UrlClassifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class DownloadManager(
    private val context: Context,
    private val dao: DownloadDao,
    private val settingsRepository: SettingsRepository,
    private val directEngine: MultiThreadDirectEngine = MultiThreadDirectEngine(),
    private val hlsEngine: HlsStreamEngine = HlsStreamEngine(),
    private val socialEngine: SocialMediaEngine = SocialMediaEngine(context),
    private val webViewSniffer: com.boltdm.app.engine.WebViewMediaSniffer = com.boltdm.app.engine.WebViewMediaSniffer(context)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val pausedIds = ConcurrentHashMap.newKeySet<Long>()
    private val canceledIds = ConcurrentHashMap.newKeySet<Long>()
    private val sessionCookies = ConcurrentHashMap<Long, String>()
    private val scheduleMutex = Mutex()

    val downloadsFlow: Flow<List<DownloadWithSegments>> = dao.observeAllWithSegments()

    private fun stagingDir(): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "staging").apply { mkdirs() }
    }

    suspend fun enqueue(
        rawUrl: String,
        customFileName: String? = null,
        threadCount: Int? = null,
        categoryOverride: DownloadCategory? = null,
        qualityPreset: VideoQualityPreset? = null,
        referer: String? = null,
        cookie: String? = null
    ): Long {
        val url = rawUrl.trim()
        val settings = settingsRepository.current()
        val sourceType = UrlClassifier.classifySource(url)
        val initialFileName = customFileName?.takeIf { it.isNotBlank() }
            ?.let { UrlClassifier.sanitizeFileName(it) }
            ?: UrlClassifier.guessFileName(url).let { guessed ->
                if (sourceType == DownloadSourceType.HLS && !guessed.endsWith(".ts") && !guessed.endsWith(".mp4")) {
                    "${guessed.substringBeforeLast('.')}.ts"
                } else {
                    guessed
                }
            }

        val isAudioFirst = UrlClassifier.isAudioFirstUrl(url)
        val quality = qualityPreset ?: if (isAudioFirst) VideoQualityPreset.AUDIO_BEST_ORIGINAL else settings.defaultQuality
        val category = categoryOverride ?: if (isAudioFirst || quality.isAudioOnly) {
            DownloadCategory.AUDIO
        } else {
            UrlClassifier.classifyCategory(initialFileName, null, sourceType)
        }
        val threads = (threadCount ?: settings.defaultThreads).coerceIn(1, 16)

        val workFile = File(stagingDir(), "dl_${System.currentTimeMillis()}_$initialFileName")

        val id = dao.insertDownload(
            DownloadEntity(
                url = url,
                fileName = initialFileName,
                savePath = workFile.absolutePath,
                category = category,
                sourceType = sourceType,
                status = DownloadStatus.QUEUED,
                threadCount = threads,
                qualityPreset = quality,
                referer = referer,
                statusDetail = "Queued"
            )
        )
        if (!cookie.isNullOrBlank()) {
            sessionCookies[id] = cookie
        }

        DownloadForegroundService.start(context)
        scheduleNext()
        return id
    }

    fun pause(downloadId: Long) {
        scope.launch {
            pausedIds.add(downloadId)
            activeJobs.remove(downloadId)?.cancel()
            socialEngine.cancel(downloadId)
            dao.updateStatus(
                id = downloadId,
                status = DownloadStatus.PAUSED,
                statusDetail = "Paused",
                resetSpeed = true
            )
            scheduleNext()
        }
    }

    fun resume(downloadId: Long) {
        scope.launch {
            pausedIds.remove(downloadId)
            canceledIds.remove(downloadId)
            dao.updateStatus(
                id = downloadId,
                status = DownloadStatus.QUEUED,
                statusDetail = "Queued to resume",
                errorMessage = null,
                resetSpeed = true
            )
            DownloadForegroundService.start(context)
            scheduleNext()
        }
    }

    fun cancel(downloadId: Long) {
        scope.launch {
            canceledIds.add(downloadId)
            activeJobs.remove(downloadId)?.cancel()
            socialEngine.cancel(downloadId)
            dao.updateStatus(
                id = downloadId,
                status = DownloadStatus.CANCELED,
                statusDetail = "Canceled",
                resetSpeed = true
            )
            scheduleNext()
        }
    }

    fun delete(downloadId: Long, deleteFile: Boolean) {
        scope.launch {
            canceledIds.add(downloadId)
            activeJobs.remove(downloadId)?.cancel()
            socialEngine.cancel(downloadId)
            val entity = dao.getById(downloadId)
            if (entity != null) {
                File(stagingDir(), "hls_$downloadId").deleteRecursively()
                File(stagingDir(), "social_$downloadId").deleteRecursively()
                if (deleteFile) {
                    entity.publishedUri?.takeIf { it.isNotBlank() }?.let { rawUri ->
                        val uri = android.net.Uri.parse(rawUri)
                        val deletedViaResolver = runCatching {
                            context.contentResolver.delete(uri, null, null) > 0
                        }.getOrDefault(false)
                        if (!deletedViaResolver) {
                            runCatching {
                                androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)?.delete()
                            }
                        }
                    }
                    runCatching {
                        val f = File(entity.savePath)
                        if (f.exists()) f.delete()
                    }
                }
            }
            dao.deleteById(downloadId)
            scheduleNext()
        }
    }

    fun pauseAll() {
        scope.launch {
            val active = dao.getByStatuses(
                listOf(DownloadStatus.QUEUED, DownloadStatus.PROBING, DownloadStatus.DOWNLOADING)
            )
            active.forEach { entity ->
                pausedIds.add(entity.id)
                activeJobs.remove(entity.id)?.cancel()
                socialEngine.cancel(entity.id)
                dao.updateStatus(entity.id, DownloadStatus.PAUSED, statusDetail = "Paused")
            }
        }
    }

    fun resumeAll() {
        scope.launch {
            val paused = dao.getByStatuses(listOf(DownloadStatus.PAUSED, DownloadStatus.FAILED))
            paused.forEach { entity ->
                pausedIds.remove(entity.id)
                canceledIds.remove(entity.id)
                dao.updateStatus(entity.id, DownloadStatus.QUEUED, statusDetail = "Queued")
            }
            if (paused.isNotEmpty()) {
                DownloadForegroundService.start(context)
                scheduleNext()
            }
        }
    }

    fun clearCompleted() {
        scope.launch {
            dao.clearCompleted()
        }
    }

    suspend fun updateYtDlp(): String = socialEngine.updateYtDlp()

    fun scheduleNext() {
        scope.launch {
            scheduleMutex.withLock {
                val settings = settingsRepository.current()
                val availableSlots = settings.maxConcurrentDownloads - activeJobs.size
                if (availableSlots <= 0) return@withLock

                val queued = dao.getByStatuses(listOf(DownloadStatus.QUEUED)).take(availableSlots)
                for (item in queued) {
                    if (activeJobs.containsKey(item.id)) continue
                    val job = scope.launch { executeDownload(item.id) }
                    activeJobs[item.id] = job
                    job.invokeOnCompletion {
                        activeJobs.remove(item.id)
                        scheduleNext()
                    }
                }
            }
        }
    }

    private suspend fun executeDownload(downloadId: Long) {
        val entity = dao.getById(downloadId) ?: return
        pausedIds.remove(downloadId)
        canceledIds.remove(downloadId)

        val settings = settingsRepository.current()
        if (settings.wifiOnly && !isOnWifi()) {
            dao.updateStatus(
                id = downloadId,
                status = DownloadStatus.PAUSED,
                statusDetail = "Waiting for Wi-Fi",
                errorMessage = "Wi-Fi only mode is enabled"
            )
            return
        }

        try {
            dao.updateStatus(
                id = downloadId,
                status = DownloadStatus.PROBING,
                statusDetail = "Connecting…",
                errorMessage = null,
                resetSpeed = true
            )

            val savedCookie = sessionCookies[downloadId]
            if (com.boltdm.app.engine.GoFileResolver.isGoFileUrl(entity.url)) {
                dao.updateStatus(downloadId, DownloadStatus.PROBING, statusDetail = "Scanning GoFile folder…")
                val entries = com.boltdm.app.engine.GoFileResolver.resolve(entity.url)
                if (entries.isEmpty()) {
                    throw IOException("Could not list files from GoFile. Try opening the link in the built-in Browser tab.")
                }
                val first = entries.first()
                val firstWorkFile = File(stagingDir(), "dl_${System.currentTimeMillis()}_${first.name}")
                val firstUpdated = entity.copy(
                    url = first.directUrl,
                    fileName = first.name,
                    savePath = firstWorkFile.absolutePath,
                    mimeType = first.mimeType,
                    category = UrlClassifier.classifyCategory(first.name, first.mimeType, DownloadSourceType.DIRECT),
                    sourceType = DownloadSourceType.DIRECT,
                    totalBytes = first.sizeBytes,
                    threadCount = minOf(entity.threadCount, 2),
                    referer = first.referer,
                    statusDetail = if (entries.size > 1) "Downloading 1 of ${entries.size} files…" else "Connecting…"
                )
                dao.updateDownload(firstUpdated)
                sessionCookies[downloadId] = first.cookie
                // Enqueue any additional files inside the same GoFile folder automatically
                entries.drop(1).forEach { extra ->
                    enqueue(
                        rawUrl = extra.directUrl,
                        customFileName = extra.name,
                        threadCount = minOf(entity.threadCount, 2),
                        referer = extra.referer,
                        cookie = extra.cookie
                    )
                }
                runDirectDownload(firstUpdated, cookie = first.cookie)
            } else {
                when (entity.sourceType) {
                    DownloadSourceType.DIRECT -> runDirectDownload(entity, cookie = savedCookie)
                    DownloadSourceType.HLS -> runHlsDownload(entity, cookie = savedCookie)
                    DownloadSourceType.SOCIAL_MEDIA -> runSocialDownload(entity)
                }
            }
        } catch (e: CancellationException) {
            if (!pausedIds.contains(downloadId) && !canceledIds.contains(downloadId)) {
                dao.updateStatus(downloadId, DownloadStatus.PAUSED, statusDetail = "Paused")
            }
            throw e
        } catch (e: Exception) {
            if (pausedIds.contains(downloadId) || canceledIds.contains(downloadId)) return
            dao.updateStatus(
                id = downloadId,
                status = DownloadStatus.FAILED,
                statusDetail = "Failed",
                errorMessage = e.message ?: "Unknown download error",
                resetSpeed = true
            )
            DownloadForegroundService.notifyFailed(context, entity.fileName, e.message)
        }
    }

    private class ReclassifySourceException(val newSource: DownloadSourceType) : Exception()

    private suspend fun runDirectDownload(initial: DownloadEntity, cookie: String? = null) {
        var current = initial
        val stagingFile = File(current.savePath)
        val existingSegments = dao.getSegments(current.id)

        val downloadedFile = try {
            directEngine.download(
                downloadId = current.id,
                url = current.url,
                outputFile = stagingFile,
                threadCount = current.threadCount,
                existingSegments = existingSegments,
                referer = current.referer,
                cookie = cookie,
                listener = object : DirectDownloadListener {
                    override suspend fun onProbed(result: ProbeResult) {
                        val lowerPath = result.finalUrl.substringBefore('?').lowercase()
                        if (UrlClassifier.isHtmlContentType(result.contentType) &&
                            !lowerPath.endsWith(".html") && !lowerPath.endsWith(".htm")
                        ) {
                            throw ReclassifySourceException(DownloadSourceType.SOCIAL_MEDIA)
                        }
                        if (UrlClassifier.classifySource(result.finalUrl, result.contentType) == DownloadSourceType.HLS) {
                            throw ReclassifySourceException(DownloadSourceType.HLS)
                        }

                        val refinedName = if (current.fileName.startsWith("download_") || !current.fileName.contains('.')) {
                            result.suggestedFileName
                        } else {
                            current.fileName
                        }
                        val refinedCategory = UrlClassifier.classifyCategory(
                            refinedName,
                            result.contentType,
                            DownloadSourceType.DIRECT
                        )
                        current = current.copy(
                            resolvedUrl = result.finalUrl,
                            fileName = refinedName,
                            mimeType = result.contentType,
                            category = refinedCategory,
                            totalBytes = result.contentLength,
                            supportsRange = result.supportsRange,
                            status = DownloadStatus.DOWNLOADING,
                            statusDetail = if (result.supportsRange) {
                                "${current.threadCount} threads active"
                            } else {
                                "Single-stream download"
                            }
                        )
                        dao.updateDownload(current)
                    }

                    override suspend fun onSegmentsReady(segments: List<SegmentEntity>) {
                        dao.upsertSegments(segments)
                    }

                    override suspend fun onSegmentUpdated(
                        segmentIndex: Int,
                        downloadedBytes: Long,
                        status: SegmentStatus
                    ) {
                        dao.updateSegmentProgress(current.id, segmentIndex, downloadedBytes, status)
                    }

                    override suspend fun onProgress(
                        downloadedBytes: Long,
                        totalBytes: Long,
                        speedBytesPerSec: Long,
                        etaSeconds: Long,
                        progressPercent: Float
                    ) {
                        val activeSegText = if (current.supportsRange) {
                            "${current.threadCount} threads"
                        } else {
                            "Downloading"
                        }
                        dao.updateProgress(
                            id = current.id,
                            downloadedBytes = downloadedBytes,
                            totalBytes = totalBytes,
                            speedBytesPerSec = speedBytesPerSec,
                            etaSeconds = etaSeconds,
                            progressPercent = progressPercent,
                            statusDetail = activeSegText
                        )
                    }
                }
            )
        } catch (reclassify: ReclassifySourceException) {
            stagingFile.delete()
            dao.deleteSegments(current.id)
            val updated = current.copy(
                sourceType = reclassify.newSource,
                category = DownloadCategory.VIDEO,
                statusDetail = if (reclassify.newSource == DownloadSourceType.SOCIAL_MEDIA) {
                    "Webpage detected — extracting video…"
                } else {
                    "HLS stream detected…"
                }
            )
            dao.updateDownload(updated)
            when (reclassify.newSource) {
                DownloadSourceType.SOCIAL_MEDIA -> runSocialDownload(updated)
                DownloadSourceType.HLS -> runHlsDownload(updated)
                DownloadSourceType.DIRECT -> Unit
            }
            return
        }

        publishAndComplete(current, downloadedFile)
    }

    private suspend fun runHlsDownload(entity: DownloadEntity, cookie: String? = null) {
        dao.updateStatus(
            id = entity.id,
            status = DownloadStatus.DOWNLOADING,
            statusDetail = "Fetching HLS playlist…"
        )

        val tempDir = File(stagingDir(), "hls_${entity.id}")
        val stagingFile = File(entity.savePath)

        val mergedFile = hlsEngine.download(
            url = entity.url,
            outputFile = stagingFile,
            tempDir = tempDir,
            threadCount = entity.threadCount,
            qualityPreset = entity.qualityPreset,
            referer = entity.referer,
            cookie = cookie,
            listener = object : HlsDownloadListener {
                override suspend fun onProgress(
                    downloadedBytes: Long,
                    estimatedTotalBytes: Long,
                    speedBytesPerSec: Long,
                    etaSeconds: Long,
                    progressPercent: Float,
                    statusDetail: String
                ) {
                    dao.updateProgress(
                        id = entity.id,
                        downloadedBytes = downloadedBytes,
                        totalBytes = estimatedTotalBytes,
                        speedBytesPerSec = speedBytesPerSec,
                        etaSeconds = etaSeconds,
                        progressPercent = progressPercent,
                        statusDetail = statusDetail
                    )
                }

                override suspend fun onMerging() {
                    dao.updateStatus(
                        id = entity.id,
                        status = DownloadStatus.MERGING,
                        statusDetail = "Merging HLS segments…",
                        resetSpeed = true
                    )
                }
            }
        )

        publishAndComplete(entity.copy(mimeType = "video/mp2t"), mergedFile)
    }

    private suspend fun runSocialDownload(entity: DownloadEntity) {
        dao.updateStatus(
            id = entity.id,
            status = DownloadStatus.DOWNLOADING,
            statusDetail = "Extracting media via yt-dlp…"
        )

        val workDir = File(stagingDir(), "social_${entity.id}")
        var lastUpdateMs = 0L

        val ytResult = try {
            socialEngine.download(
                downloadId = entity.id,
                url = entity.url,
                workDir = workDir,
                qualityPreset = entity.qualityPreset,
                threadCount = entity.threadCount,
                onStatus = { statusText ->
                    scope.launch {
                        dao.updateStatus(
                            id = entity.id,
                            status = DownloadStatus.DOWNLOADING,
                            statusDetail = statusText,
                            resetSpeed = false
                        )
                    }
                }
            ) { percent, etaSec, line ->
                val now = System.currentTimeMillis()
                if (now - lastUpdateMs >= 400L || percent >= 99.5f) {
                    lastUpdateMs = now
                    val detail = when {
                        line.contains("[Merger]", ignoreCase = true) || line.contains("[ExtractAudio]", ignoreCase = true) ->
                            "Muxing with FFmpeg…"
                        percent > 0f -> "Downloading (${entity.qualityPreset.label})"
                        else -> "Extracting video info…"
                    }
                    scope.launch {
                        dao.updateProgress(
                            id = entity.id,
                            downloadedBytes = entity.downloadedBytes,
                            totalBytes = entity.totalBytes,
                            speedBytesPerSec = 0L,
                            etaSeconds = etaSec,
                            progressPercent = percent,
                            statusDetail = detail
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (ytError: Exception) {
            if (pausedIds.contains(entity.id) || canceledIds.contains(entity.id)) return

            // Webpage Sniffer Fallback: Scan the webpage in Chromium WebView for real video/HLS streams!
            dao.updateStatus(
                id = entity.id,
                status = DownloadStatus.PROBING,
                statusDetail = "Scanning webpage for video streams…",
                resetSpeed = true
            )

            val sniffed = webViewSniffer.sniff(entity.url)
            if (sniffed != null) {
                workDir.deleteRecursively()
                val ext = when {
                    sniffed.isHls -> "ts"
                    sniffed.isAudio -> "mp3"
                    else -> "mp4"
                }
                val baseTitle = sniffed.pageTitle
                    ?.takeIf { it.isNotBlank() }
                    ?.let { UrlClassifier.sanitizeFileName(it) }
                    ?: entity.fileName.substringBeforeLast('.')
                val finalName = if (baseTitle.endsWith(".$ext", ignoreCase = true)) baseTitle else "$baseTitle.$ext"
                val newSaveFile = File(stagingDir(), "dl_${System.currentTimeMillis()}_$finalName")
                val updated = entity.copy(
                    url = sniffed.mediaUrl,
                    resolvedUrl = sniffed.mediaUrl,
                    fileName = finalName,
                    savePath = newSaveFile.absolutePath,
                    referer = sniffed.referer,
                    sourceType = if (sniffed.isHls) DownloadSourceType.HLS else DownloadSourceType.DIRECT,
                    category = if (sniffed.isAudio) DownloadCategory.AUDIO else DownloadCategory.VIDEO,
                    status = DownloadStatus.DOWNLOADING,
                    statusDetail = if (sniffed.isHls) "Stream found — downloading HLS…" else "Video found — downloading…"
                )
                dao.updateDownload(updated)

                if (sniffed.isHls) {
                    runHlsDownload(updated, cookie = sniffed.cookies)
                } else {
                    runDirectDownload(updated, cookie = sniffed.cookies)
                }
                return
            }

            throw IOException(
                "No video stream found on this page (${ytError.message ?: "Unsupported URL"})",
                ytError
            )
        }

        val finalName = UrlClassifier.sanitizeFileName(ytResult.title)
        val finalCategory = if (entity.qualityPreset.isAudioOnly) {
            DownloadCategory.AUDIO
        } else {
            UrlClassifier.classifyCategory(finalName, null, DownloadSourceType.SOCIAL_MEDIA)
        }

        val updated = entity.copy(
            fileName = finalName,
            category = finalCategory
        )
        dao.updateDownload(updated)
        publishAndComplete(updated, ytResult.outputFile)
        workDir.deleteRecursively()
    }

    private suspend fun publishAndComplete(entity: DownloadEntity, file: File) {
        if (!file.exists()) throw IOException("Output file missing after download")
        val finalSize = file.length()
        val published = FilePublisher.publishToDownloads(
            context = context,
            sourceFile = file,
            fileName = entity.fileName,
            category = entity.category,
            mimeType = entity.mimeType
        )
        dao.markCompleted(
            id = entity.id,
            savePath = published.displayPath,
            publishedUri = published.contentUri,
            downloadedBytes = finalSize,
            totalBytes = finalSize,
            statusDetail = "Saved to ${published.displayPath}"
        )
        DownloadForegroundService.notifyCompleted(context, entity.fileName, published.displayPath)
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}

package com.boltdm.app.engine

import com.boltdm.app.data.db.SegmentEntity
import com.boltdm.app.data.model.SegmentStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class ProbeResult(
    val finalUrl: String,
    val contentLength: Long,
    val supportsRange: Boolean,
    val contentType: String?,
    val suggestedFileName: String
)

interface DirectDownloadListener {
    suspend fun onProbed(result: ProbeResult) {}
    suspend fun onSegmentsReady(segments: List<SegmentEntity>) {}
    suspend fun onSegmentUpdated(segmentIndex: Int, downloadedBytes: Long, status: SegmentStatus) {}
    suspend fun onProgress(
        downloadedBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long,
        etaSeconds: Long,
        progressPercent: Float
    ) {}
}

/**
 * Multi-threaded multi-threaded HTTP/HTTPS downloader.
 * Splits range-capable files into parallel byte segments and persists exact byte offsets
 * so downloads can pause and resume without losing progress.
 */
class MultiThreadDirectEngine(
    private val client: OkHttpClient = defaultClient()
) {

    companion object {
        const val MIN_SPLIT_SIZE_BYTES = 256L * 1024L // 256 KB minimum to split into threads
        private const val BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_INTERVAL_MS = 350L
        private const val MAX_SEGMENT_RETRIES = 3

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun buildSegments(downloadId: Long, totalBytes: Long, threadCount: Int): List<SegmentEntity> {
            val safeThreads = threadCount.coerceIn(1, 16)
            if (totalBytes <= 0L || safeThreads == 1 || totalBytes < MIN_SPLIT_SIZE_BYTES) {
                return listOf(
                    SegmentEntity(
                        downloadId = downloadId,
                        segmentIndex = 0,
                        startByte = 0L,
                        endByte = if (totalBytes > 0L) totalBytes - 1L else -1L,
                        downloadedBytes = 0L,
                        status = SegmentStatus.PENDING
                    )
                )
            }

            val chunkSize = totalBytes / safeThreads
            return (0 until safeThreads).map { index ->
                val start = index * chunkSize
                val end = if (index == safeThreads - 1) totalBytes - 1L else (start + chunkSize - 1L)
                SegmentEntity(
                    downloadId = downloadId,
                    segmentIndex = index,
                    startByte = start,
                    endByte = end,
                    downloadedBytes = 0L,
                    status = SegmentStatus.PENDING
                )
            }
        }
    }

    fun probe(url: String, referer: String? = null, cookie: String? = null): ProbeResult {
        // Attempt HEAD first
        val headReq = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", USER_AGENT)
            .apply {
                if (!referer.isNullOrBlank()) header("Referer", referer)
                if (!cookie.isNullOrBlank()) header("Cookie", cookie)
            }
            .build()

        try {
            client.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val length = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val acceptRanges = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                    val contentType = resp.header("Content-Type")
                    val contentDisposition = resp.header("Content-Disposition")
                    val finalUrl = resp.request.url.toString()

                    if (length > 0L) {
                        return ProbeResult(
                            finalUrl = finalUrl,
                            contentLength = length,
                            supportsRange = acceptRanges,
                            contentType = contentType,
                            suggestedFileName = UrlClassifier.guessFileName(finalUrl, contentDisposition, contentType)
                        )
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to Range GET probe
        }

        // Fallback: GET bytes=0-0 to verify range support & total length
        val rangeReq = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-0")
            .apply {
                if (!referer.isNullOrBlank()) header("Referer", referer)
                if (!cookie.isNullOrBlank()) header("Cookie", cookie)
            }
            .build()

        client.newCall(rangeReq).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("HTTP ${resp.code}: ${resp.message}")
            }
            val finalUrl = resp.request.url.toString()
            val contentType = resp.header("Content-Type")
            val contentDisposition = resp.header("Content-Disposition")

            val (totalLength, supportsRange) = if (resp.code == 206) {
                val rangeHeader = resp.header("Content-Range") // e.g. "bytes 0-0/1048576"
                val parsedTotal = rangeHeader?.substringAfter('/', "")?.toLongOrNull() ?: -1L
                parsedTotal to true
            } else {
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val accept = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                len to accept
            }

            return ProbeResult(
                finalUrl = finalUrl,
                contentLength = totalLength,
                supportsRange = supportsRange,
                contentType = contentType,
                suggestedFileName = UrlClassifier.guessFileName(finalUrl, contentDisposition, contentType)
            )
        }
    }

    suspend fun download(
        downloadId: Long,
        url: String,
        outputFile: File,
        threadCount: Int,
        existingSegments: List<SegmentEntity>,
        referer: String? = null,
        cookie: String? = null,
        listener: DirectDownloadListener
    ): File = coroutineScope {
        val probe = probe(url, referer, cookie)
        listener.onProbed(probe)

        outputFile.parentFile?.mkdirs()

        val canResumeExisting = existingSegments.isNotEmpty() &&
            outputFile.exists() &&
            (probe.supportsRange || existingSegments.size == 1 && existingSegments[0].downloadedBytes == 0L) &&
            (probe.contentLength <= 0L || existingSegments.sumOf { it.totalBytes } == probe.contentLength)

        val segments = if (canResumeExisting) {
            existingSegments
        } else {
            val effectiveThreads = if (probe.supportsRange && probe.contentLength >= MIN_SPLIT_SIZE_BYTES) {
                threadCount.coerceIn(1, 16)
            } else {
                1
            }
            val fresh = buildSegments(downloadId, probe.contentLength, effectiveThreads)
            // Pre-allocate file size when known
            if (probe.contentLength > 0L) {
                RandomAccessFile(outputFile, "rw").use { raf ->
                    raf.setLength(probe.contentLength)
                }
            } else if (outputFile.exists()) {
                outputFile.delete()
            }
            fresh
        }

        listener.onSegmentsReady(segments)

        val totalDownloaded = AtomicLong(segments.sumOf { it.downloadedBytes })
        val segmentBytes = LongArray(segments.size) { i -> segments[i].downloadedBytes }

        // Periodic speed & progress reporter
        val progressJob = launch(Dispatchers.IO) {
            var lastBytes = totalDownloaded.get()
            var lastTime = System.currentTimeMillis()
            var smoothedSpeed = 0.0

            while (isActive) {
                delay(PROGRESS_INTERVAL_MS)
                val now = System.currentTimeMillis()
                val currentBytes = totalDownloaded.get()
                val elapsedMs = (now - lastTime).coerceAtLeast(1L)
                val instantSpeed = ((currentBytes - lastBytes).coerceAtLeast(0L) * 1000.0) / elapsedMs
                smoothedSpeed = if (smoothedSpeed <= 0.0) instantSpeed else (smoothedSpeed * 0.65 + instantSpeed * 0.35)
                val speed = smoothedSpeed.toLong()
                val eta = if (probe.contentLength > 0L && speed > 0L) {
                    ((probe.contentLength - currentBytes).coerceAtLeast(0L)) / speed
                } else {
                    -1L
                }
                val percent = if (probe.contentLength > 0L) {
                    (currentBytes.toFloat() * 100f / probe.contentLength.toFloat()).coerceIn(0f, 100f)
                } else {
                    0f
                }

                listener.onProgress(
                    downloadedBytes = currentBytes,
                    totalBytes = probe.contentLength,
                    speedBytesPerSec = speed,
                    etaSeconds = eta,
                    progressPercent = percent
                )

                lastBytes = currentBytes
                lastTime = now
            }
        }

        try {
            val jobs = segments.map { segment ->
                async(Dispatchers.IO) {
                    if (segment.status == SegmentStatus.COMPLETED ||
                        (segment.totalBytes > 0L && segment.downloadedBytes >= segment.totalBytes)
                    ) {
                        listener.onSegmentUpdated(segment.segmentIndex, segment.downloadedBytes, SegmentStatus.COMPLETED)
                        return@async
                    }

                    downloadSegmentWithRetry(
                        url = probe.finalUrl,
                        outputFile = outputFile,
                        segment = segment,
                        useRange = probe.supportsRange && segment.endByte >= segment.startByte,
                        referer = referer,
                        cookie = cookie,
                        totalDownloaded = totalDownloaded,
                        segmentBytes = segmentBytes,
                        listener = listener
                    )
                }
            }
            jobs.awaitAll()
        } finally {
            progressJob.cancel()
        }

        val finalSize = outputFile.length()
        listener.onProgress(
            downloadedBytes = finalSize,
            totalBytes = if (probe.contentLength > 0L) probe.contentLength else finalSize,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            progressPercent = 100f
        )

        outputFile
    }

    private suspend fun downloadSegmentWithRetry(
        url: String,
        outputFile: File,
        segment: SegmentEntity,
        useRange: Boolean,
        referer: String?,
        cookie: String?,
        totalDownloaded: AtomicLong,
        segmentBytes: LongArray,
        listener: DirectDownloadListener
    ) {
        var attempt = 0
        var lastError: Throwable? = null

        while (attempt < MAX_SEGMENT_RETRIES) {
            attempt++
            try {
                downloadSegmentOnce(
                    url = url,
                    outputFile = outputFile,
                    segment = segment,
                    useRange = useRange,
                    referer = referer,
                    cookie = cookie,
                    totalDownloaded = totalDownloaded,
                    segmentBytes = segmentBytes,
                    listener = listener
                )
                return
            } catch (e: CancellationException) {
                listener.onSegmentUpdated(
                    segment.segmentIndex,
                    segmentBytes[segment.segmentIndex],
                    SegmentStatus.PAUSED
                )
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt >= MAX_SEGMENT_RETRIES) {
                    listener.onSegmentUpdated(
                        segment.segmentIndex,
                        segmentBytes[segment.segmentIndex],
                        SegmentStatus.FAILED
                    )
                    throw e
                }
                delay(1000L * attempt)
            }
        }
        throw lastError ?: IOException("Segment ${segment.segmentIndex} failed")
    }

    private suspend fun downloadSegmentOnce(
        url: String,
        outputFile: File,
        segment: SegmentEntity,
        useRange: Boolean,
        referer: String?,
        cookie: String?,
        totalDownloaded: AtomicLong,
        segmentBytes: LongArray,
        listener: DirectDownloadListener
    ) = coroutineScope {
        val currentOffsetInSegment = segmentBytes[segment.segmentIndex]
        val startOffset = segment.startByte + currentOffsetInSegment

        if (useRange && startOffset > segment.endByte) {
            listener.onSegmentUpdated(segment.segmentIndex, currentOffsetInSegment, SegmentStatus.COMPLETED)
            return@coroutineScope
        }

        listener.onSegmentUpdated(segment.segmentIndex, currentOffsetInSegment, SegmentStatus.DOWNLOADING)

        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)

        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }
        if (!cookie.isNullOrBlank()) {
            requestBuilder.header("Cookie", cookie)
        }
        if (useRange) {
            requestBuilder.header("Range", "bytes=$startOffset-${segment.endByte}")
        }

        val call = client.newCall(requestBuilder.build())
        call.execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("HTTP ${response.code} for segment ${segment.segmentIndex}")
            }
            if (useRange && response.code != 206 && startOffset > 0L) {
                throw IOException("Server ignored Range header (returned ${response.code})")
            }

            val body = response.body ?: throw IOException("Empty response body")
            val input = body.byteStream()
            val buffer = ByteArray(BUFFER_SIZE)
            var lastDbReport = System.currentTimeMillis()

            RandomAccessFile(outputFile, "rw").use { raf ->
                raf.seek(if (useRange) startOffset else 0L)
                if (!useRange && currentOffsetInSegment > 0L) {
                    // Single stream restarted from byte 0
                    totalDownloaded.addAndGet(-currentOffsetInSegment)
                    segmentBytes[segment.segmentIndex] = 0L
                }

                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break

                    raf.write(buffer, 0, read)
                    segmentBytes[segment.segmentIndex] += read.toLong()
                    totalDownloaded.addAndGet(read.toLong())

                    val now = System.currentTimeMillis()
                    if (now - lastDbReport >= PROGRESS_INTERVAL_MS) {
                        listener.onSegmentUpdated(
                            segment.segmentIndex,
                            segmentBytes[segment.segmentIndex],
                            SegmentStatus.DOWNLOADING
                        )
                        lastDbReport = now
                    }
                }
            }
        }

        listener.onSegmentUpdated(
            segment.segmentIndex,
            segmentBytes[segment.segmentIndex],
            SegmentStatus.COMPLETED
        )
    }
}

private const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

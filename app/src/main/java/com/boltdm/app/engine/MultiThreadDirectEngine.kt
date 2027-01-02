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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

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
 * High-throughput multi-threaded HTTP/HTTPS downloader:
 * - Tuned OkHttp Dispatcher (maxRequestsPerHost = 24, maxRequests = 64) + 24-socket ConnectionPool
 *   so 16 parallel threads genuinely saturate CDN bandwidth instead of stalling behind OkHttp's default 5-host cap.
 * - Single shared FileChannel with lock-free positional pwrite64 (channel.write(buf, pos)) and
 *   off-heap 256 KB DirectByteBuffer filled directly from Okio BufferedSource (zero JVM heap array copies).
 * - Decouples SQLite checkpointing from the hot I/O loop: worker threads mutate lock-free AtomicLongArray
 *   in RAM while a single periodic reporter flushes progress without SQLite write-lock contention.
 */
class MultiThreadDirectEngine(
    private val client: OkHttpClient = defaultClient()
) {

    companion object {
        const val MIN_SPLIT_SIZE_BYTES = 256L * 1024L // 256 KB minimum to split into threads
        private const val DIRECT_BUFFER_SIZE = 256 * 1024 // 256 KB off-heap buffer (~8x fewer syscalls)
        private const val PROGRESS_INTERVAL_MS = 350L
        private const val SEGMENT_CHECKPOINT_INTERVAL_MS = 1500L
        private const val MAX_SEGMENT_RETRIES = 3

        fun defaultClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 24
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(24, 2, TimeUnit.MINUTES))
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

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

        var probeAttempt = 0
        while (true) {
            probeAttempt++
            client.newCall(rangeReq).execute().use { resp ->
                if ((resp.code == 429 || resp.code == 503) && probeAttempt <= 3) {
                    val retrySec = resp.header("Retry-After")?.trim()?.toLongOrNull()
                    val waitMs = if (retrySec != null && retrySec > 0L) (retrySec * 1000L).coerceIn(1_000L, 10_000L) else 2_000L * probeAttempt
                    Thread.sleep(waitMs)
                    return@use
                }
                if (!resp.isSuccessful && resp.code != 206) {
                    throw IOException("HTTP ${resp.code}: ${resp.message}")
                }
                val finalUrl = resp.request.url.toString()
                val contentType = resp.header("Content-Type")
                val contentDisposition = resp.header("Content-Disposition")

                val (totalLength, supportsRange) = if (resp.code == 206) {
                    val rangeHeader = resp.header("Content-Range")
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
        val segmentBytes = AtomicLongArray(segments.size)
        val segmentCompleted = BooleanArray(segments.size)
        segments.forEachIndexed { i, seg ->
            segmentBytes.set(i, seg.downloadedBytes)
            segmentCompleted[i] = seg.status == SegmentStatus.COMPLETED ||
                (seg.totalBytes > 0L && seg.downloadedBytes >= seg.totalBytes)
        }

        // Single periodic reporter handles BOTH UI progress and low-frequency DB checkpoints
        // so worker threads NEVER contend on SQLite's write lock during hot I/O.
        val progressJob = launch(Dispatchers.IO) {
            var lastBytes = totalDownloaded.get()
            var lastTime = System.currentTimeMillis()
            var lastCheckpointTime = lastTime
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

                if (now - lastCheckpointTime >= SEGMENT_CHECKPOINT_INTERVAL_MS) {
                    for (i in segments.indices) {
                        if (!segmentCompleted[i]) {
                            listener.onSegmentUpdated(i, segmentBytes.get(i), SegmentStatus.DOWNLOADING)
                        }
                    }
                    lastCheckpointTime = now
                }

                lastBytes = currentBytes
                lastTime = now
            }
        }

        val rateLimited = AtomicBoolean(false)
        val rateLimitGate = Semaphore(1)

        // Single shared FileChannel: FileChannel.write(ByteBuffer, position) uses lock-free pwrite64
        // safely across all concurrent worker threads with zero file-descriptor duplication.
        RandomAccessFile(outputFile, "rw").use { sharedRaf ->
            val sharedChannel = sharedRaf.channel
            try {
                val jobs = segments.map { segment ->
                    async(Dispatchers.IO) {
                        if (segmentCompleted[segment.segmentIndex]) {
                            listener.onSegmentUpdated(
                                segment.segmentIndex,
                                segmentBytes.get(segment.segmentIndex),
                                SegmentStatus.COMPLETED
                            )
                            return@async
                        }

                        downloadSegmentWithRetry(
                            url = probe.finalUrl,
                            channel = sharedChannel,
                            segment = segment,
                            useRange = probe.supportsRange && segment.endByte >= segment.startByte,
                            referer = referer,
                            cookie = cookie,
                            totalDownloaded = totalDownloaded,
                            segmentBytes = segmentBytes,
                            segmentCompleted = segmentCompleted,
                            rateLimited = rateLimited,
                            rateLimitGate = rateLimitGate,
                            listener = listener
                        )
                    }
                }
                jobs.awaitAll()
            } finally {
                progressJob.cancel()
            }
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

    private class RateLimitException(val retryAfterMs: Long, message: String) : IOException(message)

    private suspend fun downloadSegmentWithRetry(
        url: String,
        channel: FileChannel,
        segment: SegmentEntity,
        useRange: Boolean,
        referer: String?,
        cookie: String?,
        totalDownloaded: AtomicLong,
        segmentBytes: AtomicLongArray,
        segmentCompleted: BooleanArray,
        rateLimited: AtomicBoolean,
        rateLimitGate: Semaphore,
        listener: DirectDownloadListener
    ) {
        var attempt = 0
        var rateLimitRetries = 0
        var lastError: Throwable? = null

        while (attempt < MAX_SEGMENT_RETRIES) {
            try {
                if (rateLimited.get()) {
                    rateLimitGate.withPermit {
                        downloadSegmentOnce(
                            url = url,
                            channel = channel,
                            segment = segment,
                            useRange = useRange,
                            referer = referer,
                            cookie = cookie,
                            totalDownloaded = totalDownloaded,
                            segmentBytes = segmentBytes,
                            segmentCompleted = segmentCompleted,
                            listener = listener
                        )
                    }
                } else {
                    downloadSegmentOnce(
                        url = url,
                        channel = channel,
                        segment = segment,
                        useRange = useRange,
                        referer = referer,
                        cookie = cookie,
                        totalDownloaded = totalDownloaded,
                        segmentBytes = segmentBytes,
                        segmentCompleted = segmentCompleted,
                        listener = listener
                    )
                }
                return
            } catch (e: CancellationException) {
                listener.onSegmentUpdated(
                    segment.segmentIndex,
                    segmentBytes.get(segment.segmentIndex),
                    SegmentStatus.PAUSED
                )
                throw e
            } catch (e: RateLimitException) {
                lastError = e
                rateLimited.set(true)
                rateLimitRetries++
                if (rateLimitRetries > 5) {
                    listener.onSegmentUpdated(
                        segment.segmentIndex,
                        segmentBytes.get(segment.segmentIndex),
                        SegmentStatus.FAILED
                    )
                    throw e
                }
                delay(e.retryAfterMs.coerceIn(1_500L, 12_000L))
            } catch (e: Exception) {
                lastError = e
                attempt++
                if (attempt >= MAX_SEGMENT_RETRIES) {
                    listener.onSegmentUpdated(
                        segment.segmentIndex,
                        segmentBytes.get(segment.segmentIndex),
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
        channel: FileChannel,
        segment: SegmentEntity,
        useRange: Boolean,
        referer: String?,
        cookie: String?,
        totalDownloaded: AtomicLong,
        segmentBytes: AtomicLongArray,
        segmentCompleted: BooleanArray,
        listener: DirectDownloadListener
    ) = coroutineScope {
        val segIdx = segment.segmentIndex
        val currentOffsetInSegment = segmentBytes.get(segIdx)
        val startOffset = segment.startByte + currentOffsetInSegment

        if (useRange && startOffset > segment.endByte) {
            segmentCompleted[segIdx] = true
            listener.onSegmentUpdated(segIdx, currentOffsetInSegment, SegmentStatus.COMPLETED)
            return@coroutineScope
        }

        listener.onSegmentUpdated(segIdx, currentOffsetInSegment, SegmentStatus.DOWNLOADING)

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
            if (response.code == 429 || response.code == 503) {
                val retrySec = response.header("Retry-After")?.trim()?.toLongOrNull()
                val waitMs = if (retrySec != null && retrySec > 0L) retrySec * 1000L else 2_500L
                throw RateLimitException(waitMs, "HTTP ${response.code} (rate limited) for segment $segIdx")
            }
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("HTTP ${response.code} for segment $segIdx")
            }
            if (useRange && response.code != 206 && startOffset > 0L) {
                throw IOException("Server ignored Range header (returned ${response.code})")
            }

            val body = response.body ?: throw IOException("Empty response body")
            val source = body.source()
            val directBuffer = ByteBuffer.allocateDirect(DIRECT_BUFFER_SIZE)

            var writePos = if (useRange) startOffset else 0L
            if (!useRange && currentOffsetInSegment > 0L) {
                totalDownloaded.addAndGet(-currentOffsetInSegment)
                segmentBytes.set(segIdx, 0L)
            }

            // Tight zero-copy-to-native hot loop: Okio fills DirectByteBuffer -> lock-free pwrite64
            while (true) {
                ensureActive()
                directBuffer.clear()
                val read = source.read(directBuffer)
                if (read == -1) break
                if (read == 0) continue

                directBuffer.flip()
                while (directBuffer.hasRemaining()) {
                    val written = channel.write(directBuffer, writePos)
                    writePos += written
                }

                segmentBytes.addAndGet(segIdx, read.toLong())
                totalDownloaded.addAndGet(read.toLong())
            }
        }

        segmentCompleted[segIdx] = true
        listener.onSegmentUpdated(
            segIdx,
            segmentBytes.get(segIdx),
            SegmentStatus.COMPLETED
        )
    }
}

private const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

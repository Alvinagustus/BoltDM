package com.boltdm.app.engine

import com.boltdm.app.data.model.VideoQualityPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

interface HlsDownloadListener {
    suspend fun onProgress(
        downloadedBytes: Long,
        estimatedTotalBytes: Long,
        speedBytesPerSec: Long,
        etaSeconds: Long,
        progressPercent: Float,
        statusDetail: String
    )
    suspend fun onMerging()
}

/**
 * Multi-threaded HLS (.m3u8) stream downloader with resumable segment caching and AES-128 support.
 */
class HlsStreamEngine(
    private val client: OkHttpClient = MultiThreadDirectEngine.defaultClient()
) {

    suspend fun download(
        url: String,
        outputFile: File,
        tempDir: File,
        threadCount: Int,
        qualityPreset: VideoQualityPreset,
        referer: String? = null,
        cookie: String? = null,
        listener: HlsDownloadListener
    ): File = coroutineScope {
        tempDir.mkdirs()
        outputFile.parentFile?.mkdirs()

        val initialText = fetchText(url, referer, cookie)
        val parsed = HlsParser.parse(initialText, url)

        val mediaPlaylist = when (parsed) {
            is HlsPlaylist.Media -> parsed
            is HlsPlaylist.Master -> {
                val chosen = selectVariant(parsed.variants, qualityPreset)
                    ?: throw IOException("No playable HLS variants found")
                val variantText = fetchText(chosen.url, referer, cookie)
                when (val sub = HlsParser.parse(variantText, chosen.url)) {
                    is HlsPlaylist.Media -> sub
                    is HlsPlaylist.Master -> throw IOException("Nested master HLS playlists are not supported")
                }
            }
        }

        val segments = mediaPlaylist.segments
        if (segments.isEmpty()) {
            throw IOException("HLS playlist contains no media segments")
        }
        if (segments.size > 10_000) {
            throw IOException("HLS playlist exceeds maximum supported segment limit")
        }

        // Download optional fMP4 init segment
        val initFile = mediaPlaylist.initSegmentUrl?.let { initUrl ->
            val target = File(tempDir, "init.mp4")
            if (!target.exists() || target.length() == 0L) {
                val bytes = fetchBytes(initUrl, referer, cookie)
                target.writeBytes(bytes)
            }
            target
        }

        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val completedCount = AtomicInteger(0)
        val downloadedBytes = AtomicLong(0L)
        val lastProgressMs = AtomicLong(0L)
        val startTime = System.currentTimeMillis()

        // Count already-downloaded segments for resume
        segments.forEach { seg ->
            val segFile = segmentFile(tempDir, seg.index)
            if (segFile.exists() && segFile.length() > 0L) {
                completedCount.incrementAndGet()
                downloadedBytes.addAndGet(segFile.length())
            }
        }

        val semaphore = Semaphore(threadCount.coerceIn(1, 16))
        val jobs = segments.map { seg ->
            async(Dispatchers.IO) {
                val segFile = segmentFile(tempDir, seg.index)
                if (segFile.exists() && segFile.length() > 0L) {
                    return@async
                }

                semaphore.withPermit {
                    ensureActive()
                    var raw = fetchBytes(seg.url, referer, cookie)
                    val enc = seg.encryptionKey
                    if (enc != null && enc.method.equals("AES-128", ignoreCase = true) && enc.uri != null) {
                        val keyBytes = keyCache.getOrPut(enc.uri) { fetchBytes(enc.uri, referer, cookie) }
                        raw = decryptAes128(raw, keyBytes, enc.ivHex, seg.index)
                    }

                    // Atomic write via .part file so resume never trusts a half-written segment
                    val partFile = File(tempDir, "${segFile.name}.part")
                    partFile.writeBytes(raw)
                    partFile.renameTo(segFile)

                    val done = completedCount.incrementAndGet()
                    val bytes = downloadedBytes.addAndGet(raw.size.toLong())
                    val now = System.currentTimeMillis()
                    val prev = lastProgressMs.get()
                    if (done == segments.size || (now - prev >= 300L && lastProgressMs.compareAndSet(prev, now))) {
                        val elapsedSec = ((now - startTime) / 1000.0).coerceAtLeast(0.25)
                        val speed = (bytes / elapsedSec).toLong()
                        val percent = (done * 100f / segments.size).coerceIn(0f, 99f)
                        val estTotal = if (done > 0) (bytes * segments.size) / done else -1L
                        val eta = if (estTotal > bytes && speed > 0L) (estTotal - bytes) / speed else -1L

                        listener.onProgress(
                            downloadedBytes = bytes,
                            estimatedTotalBytes = estTotal,
                            speedBytesPerSec = speed,
                            etaSeconds = eta,
                            progressPercent = percent,
                            statusDetail = "HLS segment $done/${segments.size}"
                        )
                    }
                }
            }
        }
        jobs.awaitAll()

        listener.onMerging()

        // Zero-copy kernel-space merge via FileChannel.transferTo (sendfile / copy_file_range)
        FileOutputStream(outputFile).channel.use { outChannel ->
            initFile?.let { transferFileZeroCopy(it, outChannel) }
            for (seg in segments) {
                ensureActive()
                transferFileZeroCopy(segmentFile(tempDir, seg.index), outChannel)
            }
        }

        // Clean up temporary segment directory after successful merge
        tempDir.deleteRecursively()

        outputFile
    }

    private fun transferFileZeroCopy(src: File, dstChannel: java.nio.channels.FileChannel) {
        java.io.FileInputStream(src).channel.use { inChannel ->
            var pos = 0L
            val size = inChannel.size()
            while (pos < size) {
                val transferred = inChannel.transferTo(pos, minOf(8L * 1024L * 1024L, size - pos), dstChannel)
                if (transferred <= 0L) break
                pos += transferred
            }
        }
    }

    private fun segmentFile(tempDir: File, index: Int): File =
        File(tempDir, String.format("seg_%06d.ts", index))

    private fun selectVariant(variants: List<HlsVariant>, preset: VideoQualityPreset): HlsVariant? {
        if (variants.isEmpty()) return null
        val sorted = variants.sortedByDescending { it.height ?: (it.bandwidth / 1000).toInt() }
        val maxHeight = when (preset) {
            VideoQualityPreset.BEST -> Int.MAX_VALUE
            VideoQualityPreset.P1080 -> 1080
            VideoQualityPreset.P720 -> 720
            VideoQualityPreset.P480 -> 480
            VideoQualityPreset.AUDIO_ONLY,
            VideoQualityPreset.AUDIO_BEST_ORIGINAL,
            VideoQualityPreset.AUDIO_LOSSLESS -> 360
        }
        return sorted.firstOrNull { (it.height ?: 0) <= maxHeight } ?: sorted.last()
    }

    private fun fetchText(url: String, referer: String?, cookie: String?): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .apply {
                if (!referer.isNullOrBlank()) header("Referer", referer)
                if (!cookie.isNullOrBlank()) header("Cookie", cookie)
            }
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} fetching HLS playlist")
            return resp.body?.string() ?: throw IOException("Empty HLS playlist")
        }
    }

    private fun fetchBytes(url: String, referer: String?, cookie: String?): ByteArray {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .apply {
                if (!referer.isNullOrBlank()) header("Referer", referer)
                if (!cookie.isNullOrBlank()) header("Cookie", cookie)
            }
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} fetching HLS segment")
            return resp.body?.bytes() ?: throw IOException("Empty HLS segment")
        }
    }

    private fun decryptAes128(
        data: ByteArray,
        keyBytes: ByteArray,
        ivHex: String?,
        sequenceNumber: Int
    ): ByteArray {
        val iv = if (!ivHex.isNullOrBlank()) {
            val padded = ivHex.padStart(32, '0').takeLast(32)
            ByteArray(16) { i -> padded.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } else {
            ByteBuffer.allocate(16).putLong(0L).putLong(sequenceNumber.toLong()).array()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }
}

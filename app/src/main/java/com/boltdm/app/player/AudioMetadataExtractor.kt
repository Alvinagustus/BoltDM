package com.boltdm.app.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import com.boltdm.app.data.db.DownloadEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class AudioTrackMetadata(
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long,
    val codec: String,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val artwork: Bitmap?,
    val dominantColorArgb: Int
) {
    val qualityBadge: String
        get() = buildList {
            if (codec.isNotBlank()) add(codec)
            if (sampleRateHz > 0) {
                val khz = sampleRateHz / 1000.0
                val formatted = if (sampleRateHz % 1000 == 0) "${sampleRateHz / 1000} kHz" else String.format(Locale.US, "%.1f kHz", khz)
                add(formatted)
            }
            if (bitrateKbps > 0) add("$bitrateKbps kbps")
        }.joinToString(" · ").ifBlank { codec.ifBlank { "AUDIO" } }
}

/**
 * Extracts real embedded audio tags (Title, Artist, Album, Duration, Bitrate, Sample Rate,
 * Codec, and Embedded Cover Art) with an in-memory LRU cache, bounded concurrency, and dominant-color sampler.
 */
class AudioMetadataExtractor(private val context: Context) {

    private val cache = object : LruCache<String, AudioTrackMetadata>(64) {}
    private val extractSemaphore = Semaphore(3)

    fun getCached(entity: DownloadEntity): AudioTrackMetadata? {
        val key = entity.publishedUri ?: entity.savePath
        return cache.get(key)
    }

    suspend fun extract(entity: DownloadEntity): AudioTrackMetadata {
        val key = entity.publishedUri ?: entity.savePath
        cache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            extractSemaphore.withPermit {
                cache.get(key)?.let { return@withPermit it }
                val fallbackTitle = entity.fileName.substringBeforeLast('.').ifBlank { entity.fileName }
                val fallbackExt = entity.fileName.substringAfterLast('.', "AUDIO").uppercase(Locale.US)

            var title: String? = null
            var artist: String? = null
            var album: String? = null
            var durationMs = 0L
            var bitrateKbps = 0
            var sampleRateHz = 0
            var codec = fallbackExt
            var artwork: Bitmap? = null

            val retriever = MediaMetadataRetriever()
            try {
                if (!entity.publishedUri.isNullOrBlank()) {
                    retriever.setDataSource(context, Uri.parse(entity.publishedUri))
                } else {
                    val f = File(entity.savePath)
                    if (f.exists()) retriever.setDataSource(f.absolutePath)
                }

                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.takeIf { it.isNotBlank() }
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.takeIf { it.isNotBlank() }
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.trim()?.takeIf { it.isNotBlank() }
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.takeIf { it.isNotBlank() }
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val rawBitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
                if (rawBitrate > 0) bitrateKbps = rawBitrate / 1000
                val rawSampleRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 0
                if (rawSampleRate > 0) sampleRateHz = rawSampleRate

                val artBytes = retriever.embeddedPicture
                if (artBytes != null && artBytes.isNotEmpty()) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, opts)
                    val sample = computeInSampleSize(opts.outWidth, opts.outHeight, 512)
                    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                    artwork = BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, decodeOpts)
                }
            } catch (_: Exception) {
                // Keep fallbacks
            } finally {
                runCatching { retriever.release() }
            }

            // Use MediaExtractor to fill sample rate & codec if MediaMetadataRetriever omitted them
            if (sampleRateHz == 0 || codec == "AUDIO") {
                val extractor = MediaExtractor()
                try {
                    if (!entity.publishedUri.isNullOrBlank()) {
                        extractor.setDataSource(context, Uri.parse(entity.publishedUri), null)
                    } else {
                        val f = File(entity.savePath)
                        if (f.exists()) extractor.setDataSource(f.absolutePath)
                    }
                    for (i in 0 until extractor.trackCount) {
                        val fmt = extractor.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            if (sampleRateHz == 0 && fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRateHz = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            codec = friendlyCodec(mime, fallbackExt)
                            break
                        }
                    }
                } catch (_: Exception) {
                    // Ignore
                } finally {
                    runCatching { extractor.release() }
                }
            }

            val dominant = artwork?.let { extractDominantColor(it) } ?: DEFAULT_ART_ACCENT
            val meta = AudioTrackMetadata(
                title = title ?: fallbackTitle,
                artist = artist ?: (entity.statusDetail?.takeIf { it.isNotBlank() && it != "Completed" } ?: "Unknown Artist"),
                album = album,
                durationMs = durationMs,
                codec = codec,
                bitrateKbps = bitrateKbps,
                sampleRateHz = sampleRateHz,
                artwork = artwork,
                dominantColorArgb = dominant
            )
            cache.put(key, meta)
            meta
            }
        }
    }

    private fun friendlyCodec(mime: String, fallbackExt: String): String = when (mime.lowercase(Locale.US)) {
        "audio/flac" -> "FLAC"
        "audio/mpeg" -> "MP3"
        "audio/mp4a-latm" -> "AAC"
        "audio/opus" -> "OPUS"
        "audio/vorbis" -> "OGG"
        "audio/raw" -> "WAV"
        "audio/alac" -> "ALAC"
        else -> fallbackExt
    }

    private fun computeInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var inSampleSize = 1
        var w = width
        var h = height
        while (w > maxDim * 2 || h > maxDim * 2) {
            inSampleSize *= 2
            w /= 2
            h /= 2
        }
        return inSampleSize
    }

    companion object {
        private const val DEFAULT_ART_ACCENT = 0xFF8E244D.toInt()

        fun extractDominantColor(bitmap: Bitmap): Int {
            return try {
                val scaled = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
                var rSum = 0L
                var gSum = 0L
                var bSum = 0L
                var count = 0L
                for (y in 0 until scaled.height) {
                    for (x in 0 until scaled.width) {
                        val px = scaled.getPixel(x, y)
                        val r = Color.red(px)
                        val g = Color.green(px)
                        val b = Color.blue(px)
                        // Favor vivid mid-tone pixels over pure black/white
                        val maxC = maxOf(r, g, b)
                        val minC = minOf(r, g, b)
                        val weight = if (maxC - minC > 30) 3L else 1L
                        rSum += r * weight
                        gSum += g * weight
                        bSum += b * weight
                        count += weight
                    }
                }
                if (scaled != bitmap) scaled.recycle()
                if (count == 0L) return DEFAULT_ART_ACCENT
                Color.rgb(
                    (rSum / count).toInt().coerceIn(28, 220),
                    (gSum / count).toInt().coerceIn(24, 210),
                    (bSum / count).toInt().coerceIn(28, 220)
                )
            } catch (_: Exception) {
                DEFAULT_ART_ACCENT
            }
        }
    }
}

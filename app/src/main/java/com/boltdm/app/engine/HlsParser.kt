package com.boltdm.app.engine

import java.net.URI

data class HlsVariant(
    val url: String,
    val bandwidth: Long,
    val width: Int?,
    val height: Int?
)

data class HlsEncryptionKey(
    val method: String,
    val uri: String?,
    val ivHex: String?
)

data class HlsMediaSegment(
    val index: Int,
    val url: String,
    val durationSec: Double,
    val encryptionKey: HlsEncryptionKey? = null
)

sealed class HlsPlaylist {
    data class Master(val variants: List<HlsVariant>) : HlsPlaylist()
    data class Media(
        val segments: List<HlsMediaSegment>,
        val initSegmentUrl: String? = null
    ) : HlsPlaylist()
}

object HlsParser {

    fun parse(playlistContent: String, baseUrl: String): HlsPlaylist {
        val lines = playlistContent
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            return parseMaster(lines, baseUrl)
        }
        return parseMedia(lines, baseUrl)
    }

    private fun parseMaster(lines: List<String>, baseUrl: String): HlsPlaylist.Master {
        val variants = mutableListOf<HlsVariant>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = line.substringAfter("#EXT-X-STREAM-INF:")
                val bandwidth = Regex("""BANDWIDTH=(\d+)""").find(attrs)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val resolutionMatch = Regex("""RESOLUTION=(\d+)x(\d+)""").find(attrs)
                val width = resolutionMatch?.groupValues?.get(1)?.toIntOrNull()
                val height = resolutionMatch?.groupValues?.get(2)?.toIntOrNull()

                // Next non-comment line is the variant URI
                var j = i + 1
                while (j < lines.size && lines[j].startsWith("#")) j++
                if (j < lines.size) {
                    variants += HlsVariant(
                        url = resolveUrl(baseUrl, lines[j]),
                        bandwidth = bandwidth,
                        width = width,
                        height = height
                    )
                    i = j
                }
            }
            i++
        }
        return HlsPlaylist.Master(variants)
    }

    private fun parseMedia(lines: List<String>, baseUrl: String): HlsPlaylist.Media {
        val segments = mutableListOf<HlsMediaSegment>()
        var initUrl: String? = null
        var currentKey: HlsEncryptionKey? = null
        var pendingDuration = 0.0
        var segmentIndex = 0

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MAP:") -> {
                    val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                    if (uri != null) initUrl = resolveUrl(baseUrl, uri)
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("""METHOD=([^,\s]+)""").find(line)?.groupValues?.get(1) ?: "NONE"
                    if (method == "NONE") {
                        currentKey = null
                    } else {
                        val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                        val iv = Regex("""IV=0x([0-9a-fA-F]+)""").find(line)?.groupValues?.get(1)
                        currentKey = HlsEncryptionKey(
                            method = method,
                            uri = uri?.let { resolveUrl(baseUrl, it) },
                            ivHex = iv
                        )
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    pendingDuration = line
                        .substringAfter("#EXTINF:")
                        .substringBefore(',')
                        .trim()
                        .toDoubleOrNull() ?: 0.0
                }
                !line.startsWith("#") -> {
                    segments += HlsMediaSegment(
                        index = segmentIndex++,
                        url = resolveUrl(baseUrl, line),
                        durationSec = pendingDuration,
                        encryptionKey = currentKey
                    )
                    pendingDuration = 0.0
                }
            }
        }
        return HlsPlaylist.Media(segments = segments, initSegmentUrl = initUrl)
    }

    fun resolveUrl(baseUrl: String, relative: String): String {
        if (relative.startsWith("http://", ignoreCase = true) ||
            relative.startsWith("https://", ignoreCase = true)
        ) {
            return relative
        }
        return try {
            URI(baseUrl).resolve(relative).toString()
        } catch (_: Exception) {
            relative
        }
    }
}

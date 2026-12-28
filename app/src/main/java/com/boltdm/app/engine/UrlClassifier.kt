package com.boltdm.app.engine

import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

object UrlClassifier {

    private val URL_REGEX = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

    private val SOCIAL_HOSTS = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "music.youtube.com",
        "tiktok.com", "www.tiktok.com", "vm.tiktok.com", "vt.tiktok.com", "m.tiktok.com",
        "instagram.com", "www.instagram.com", "instagr.am",
        "twitter.com", "www.twitter.com", "mobile.twitter.com", "x.com", "www.x.com",
        "facebook.com", "www.facebook.com", "m.facebook.com", "fb.watch", "fb.com",
        "ok.ru", "www.ok.ru", "m.ok.ru", "odnoklassniki.ru", "www.odnoklassniki.ru",
        "vk.com", "www.vk.com", "m.vk.com", "vkvideo.ru", "www.vkvideo.ru",
        "rutube.ru", "www.rutube.ru",
        "vimeo.com", "www.vimeo.com", "player.vimeo.com",
        "reddit.com", "www.reddit.com", "v.redd.it", "old.reddit.com",
        "twitch.tv", "www.twitch.tv", "clips.twitch.tv",
        "dailymotion.com", "www.dailymotion.com", "dai.ly",
        "soundcloud.com", "www.soundcloud.com", "m.soundcloud.com", "on.soundcloud.com",
        "open.spotify.com", "spotify.com", "spotify.link",
        "audiomack.com", "www.audiomack.com",
        "deezer.com", "www.deezer.com", "deezer.page.link",
        "bilibili.com", "www.bilibili.com", "b23.tv",
        "pinterest.com", "www.pinterest.com", "pin.it",
        "threads.net", "www.threads.net",
        "rumble.com", "www.rumble.com",
        "kick.com", "www.kick.com",
        "streamable.com", "www.streamable.com",
        "odysee.com", "www.odysee.com",
        "loom.com", "www.loom.com",
        "medal.tv", "www.medal.tv",
        "bandcamp.com", "mixcloud.com", "www.mixcloud.com",
        "nicovideo.jp", "www.nicovideo.jp",
        "douyin.com", "www.douyin.com", "v.douyin.com",
        "weibo.com", "www.weibo.com",
        "ted.com", "www.ted.com"
    )

    private val AUDIO_FIRST_HOSTS = setOf(
        "music.youtube.com",
        "soundcloud.com", "www.soundcloud.com", "m.soundcloud.com", "on.soundcloud.com",
        "open.spotify.com", "spotify.com", "spotify.link",
        "bandcamp.com",
        "mixcloud.com", "www.mixcloud.com",
        "audiomack.com", "www.audiomack.com",
        "deezer.com", "www.deezer.com", "deezer.page.link"
    )

    private val VIDEO_PAGE_PATH_SEGMENTS = listOf(
        "/video/", "/videos/", "/watch", "/reel/", "/reels/", "/shorts/", "/embed/", "/clip/"
    )

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "webm", "avi", "mov", "flv", "wmv", "m4v", "3gp", "ts", "mpg", "mpeg", "m3u8"
    )
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr"
    )
    private val DOCUMENT_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "md", "epub", "rtf", "odt"
    )
    private val COMPRESSED_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "iso"
    )
    private val PROGRAM_EXTENSIONS = setOf(
        "apk", "apks", "xapk", "aab", "exe", "msi", "dmg", "deb", "rpm", "appimage"
    )
    private val DIRECT_FILE_EXTENSIONS =
        VIDEO_EXTENSIONS + AUDIO_EXTENSIONS + DOCUMENT_EXTENSIONS + COMPRESSED_EXTENSIONS + PROGRAM_EXTENSIONS +
            setOf("jpg", "jpeg", "png", "gif", "webp", "svg", "bin", "img")

    fun extractUrlFromText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = URL_REGEX.find(text.trim()) ?: return null
        return match.value.trimEnd('.', ',', ')', ']', ';')
    }

    fun isValidHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try {
            val uri = URI(url.trim())
            val scheme = uri.scheme?.lowercase(Locale.US)
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URI(url.trim()).host?.lowercase(Locale.US) }.getOrNull().orEmpty()
        return host == "youtu.be" ||
            host == "youtube.com" ||
            host.endsWith(".youtube.com")
    }

    fun isSpotifyUrl(url: String): Boolean {
        val host = runCatching { URI(url.trim()).host?.lowercase(Locale.US) }.getOrNull().orEmpty()
        return host == "open.spotify.com" ||
            host == "spotify.com" ||
            host == "spotify.link" ||
            host.endsWith(".spotify.com")
    }

    fun isAudioFirstUrl(url: String): Boolean {
        val host = runCatching { URI(url.trim()).host?.lowercase(Locale.US) }.getOrNull().orEmpty()
        return host in AUDIO_FIRST_HOSTS || host.endsWith(".bandcamp.com")
    }

    fun isHtmlContentType(contentType: String?): Boolean {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return mime == "text/html" || mime == "application/xhtml+xml"
    }

    fun classifySource(url: String, contentType: String? = null): DownloadSourceType {
        val lowerUrl = url.lowercase(Locale.US)
        val lowerMime = contentType?.lowercase(Locale.US).orEmpty()

        if (lowerMime.contains("mpegurl") ||
            lowerMime.contains("vnd.apple.mpegurl") ||
            lowerUrl.substringBefore('?').substringBefore('#').endsWith(".m3u8") ||
            lowerUrl.contains(".m3u8?")
        ) {
            return DownloadSourceType.HLS
        }

        val uri = runCatching { URI(url.trim()) }.getOrNull()
        val host = uri?.host?.lowercase(Locale.US).orEmpty()
        val path = uri?.path?.lowercase(Locale.US).orEmpty()
        val ext = path.substringAfterLast('/', "").substringAfterLast('.', "")
        val hasDirectFileExt = ext.isNotEmpty() && ext in DIRECT_FILE_EXTENSIONS && ext != "m3u8"

        if (host in SOCIAL_HOSTS || SOCIAL_HOSTS.any { host.endsWith(".$it") }) {
            if (hasDirectFileExt) {
                return DownloadSourceType.DIRECT
            }
            return DownloadSourceType.SOCIAL_MEDIA
        }

        // Heuristic: webpage URLs with /video/, /watch, /reel/, /shorts/ and no file extension
        if (!hasDirectFileExt && VIDEO_PAGE_PATH_SEGMENTS.any { path.contains(it) }) {
            return DownloadSourceType.SOCIAL_MEDIA
        }

        // If server already told us it's HTML and URL isn't explicitly .html/.htm, route to yt-dlp
        if (isHtmlContentType(contentType) && ext != "html" && ext != "htm") {
            return DownloadSourceType.SOCIAL_MEDIA
        }

        return DownloadSourceType.DIRECT
    }

    fun guessFileName(
        url: String,
        contentDisposition: String? = null,
        contentType: String? = null
    ): String {
        if (!contentDisposition.isNullOrBlank()) {
            val utf8Match = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""")
                .find(contentDisposition)
            if (utf8Match != null) {
                val decoded = runCatching {
                    URLDecoder.decode(utf8Match.groupValues[1].trim(), StandardCharsets.UTF_8.name())
                }.getOrNull()
                if (!decoded.isNullOrBlank()) return sanitizeFileName(decoded)
            }

            val simpleMatch = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
                .find(contentDisposition)
            if (simpleMatch != null) {
                val name = simpleMatch.groupValues[1].trim()
                if (name.isNotBlank()) return sanitizeFileName(name)
            }
        }

        val pathSegment = try {
            val path = URI(url.trim()).path.orEmpty()
            path.substringAfterLast('/').takeIf { it.isNotBlank() }?.let {
                runCatching { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }.getOrDefault(it)
            }
        } catch (_: Exception) {
            null
        }

        val baseName = if (!pathSegment.isNullOrBlank() && pathSegment != "watch") {
            sanitizeFileName(pathSegment)
        } else {
            val host = runCatching { URI(url.trim()).host?.removePrefix("www.") }.getOrNull()
                ?: "download"
            "${sanitizeFileName(host)}_${System.currentTimeMillis() / 1000}"
        }

        if (!baseName.contains('.') && !contentType.isNullOrBlank()) {
            val ext = extensionFromMime(contentType)
            if (ext != null) return "$baseName.$ext"
        }

        return baseName
    }

    fun classifyCategory(
        fileName: String,
        mimeType: String? = null,
        sourceType: DownloadSourceType = DownloadSourceType.DIRECT
    ): DownloadCategory {
        if (sourceType == DownloadSourceType.HLS) return DownloadCategory.VIDEO

        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        when {
            ext in VIDEO_EXTENSIONS -> return DownloadCategory.VIDEO
            ext in AUDIO_EXTENSIONS -> return DownloadCategory.AUDIO
            ext in DOCUMENT_EXTENSIONS -> return DownloadCategory.DOCUMENT
            ext in COMPRESSED_EXTENSIONS -> return DownloadCategory.COMPRESSED
            ext in PROGRAM_EXTENSIONS -> return DownloadCategory.PROGRAM
        }

        val mime = mimeType?.lowercase(Locale.US).orEmpty()
        return when {
            mime.startsWith("video/") -> DownloadCategory.VIDEO
            mime.startsWith("audio/") -> DownloadCategory.AUDIO
            mime.contains("pdf") || mime.startsWith("text/") || mime.contains("document") -> DownloadCategory.DOCUMENT
            mime.contains("zip") || mime.contains("compressed") || mime.contains("rar") || mime.contains("tar") -> DownloadCategory.COMPRESSED
            mime.contains("android.package-archive") || mime.contains("executable") -> DownloadCategory.PROGRAM
            sourceType == DownloadSourceType.SOCIAL_MEDIA -> DownloadCategory.VIDEO
            else -> DownloadCategory.OTHER
        }
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace(Regex("""[\\/:*?"<>|\r\n\t]"""), "_")
            .replace("..", "_")
            .trim()
            .trim('.')
            .take(180)
        return cleaned.ifBlank { "download_${System.currentTimeMillis()}" }
    }

    private fun extensionFromMime(contentType: String): String? {
        val mime = contentType.substringBefore(';').trim().lowercase(Locale.US)
        return when (mime) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            "audio/mpeg" -> "mp3"
            "audio/mp4" -> "m4a"
            "audio/ogg" -> "ogg"
            "audio/flac" -> "flac"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/vnd.android.package-archive" -> "apk"
            "application/vnd.apple.mpegurl", "application/x-mpegurl" -> "mp4"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> null
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 B/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0L) return "--:--"
        val hrs = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hrs > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }
}

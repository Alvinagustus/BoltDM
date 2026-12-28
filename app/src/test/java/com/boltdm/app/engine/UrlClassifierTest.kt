package com.boltdm.app.engine

import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlClassifierTest {

    @Test
    fun extractsUrlFromSharedSocialText() {
        val text = "Watch this cool video! https://youtu.be/dQw4w9WgXcQ?si=abc123."
        assertEquals("https://youtu.be/dQw4w9WgXcQ?si=abc123", UrlClassifier.extractUrlFromText(text))
        assertNull(UrlClassifier.extractUrlFromText("no links here"))
    }

    @Test
    fun classifiesDirectHlsAndSocialSourcesIncludingOkRu() {
        assertEquals(
            DownloadSourceType.SOCIAL_MEDIA,
            UrlClassifier.classifySource("https://www.youtube.com/watch?v=abc123")
        )
        assertEquals(
            DownloadSourceType.SOCIAL_MEDIA,
            UrlClassifier.classifySource("https://ok.ru/video/10158717471480")
        )
        assertEquals(
            DownloadSourceType.SOCIAL_MEDIA,
            UrlClassifier.classifySource("https://some-unknown-site.example/video/987654")
        )
        assertEquals(
            DownloadSourceType.SOCIAL_MEDIA,
            UrlClassifier.classifySource("https://some-site.example/page", "text/html; charset=utf-8")
        )
        assertEquals(
            DownloadSourceType.SOCIAL_MEDIA,
            UrlClassifier.classifySource("https://vm.tiktok.com/ZM8abc/")
        )
        assertEquals(
            DownloadSourceType.SOCIAL_MEDIA,
            UrlClassifier.classifySource("https://www.instagram.com/reel/Cx123/")
        )
        assertEquals(
            DownloadSourceType.HLS,
            UrlClassifier.classifySource("https://cdn.example.com/live/master.m3u8?token=xyz")
        )
        assertEquals(
            DownloadSourceType.DIRECT,
            UrlClassifier.classifySource("https://cdn.example.com/files/archive.zip")
        )
    }

    @Test
    fun extractsReadableYtDlpErrorIgnoringWarnings() {
        val raw = """
            WARNING: Your yt-dlp version (2025.11.12) is older than 90 days!
            WARNING: [youtube] Falling back to generic n function search
            ERROR: [youtube] ofiJj5ZtQ10: Requested format is not available.
        """.trimIndent()

        assertEquals(
            "[youtube] ofiJj5ZtQ10: Requested format is not available.",
            SocialMediaEngine.extractReadableError(raw)
        )
    }

    @Test
    fun parsesContentDispositionAndCategorizesFiles() {
        val name = UrlClassifier.guessFileName(
            url = "https://example.com/download?id=99",
            contentDisposition = """attachment; filename*=UTF-8''my%20movie%204k.mp4""",
            contentType = "video/mp4"
        )
        assertEquals("my movie 4k.mp4", name)
        assertEquals(DownloadCategory.VIDEO, UrlClassifier.classifyCategory(name, "video/mp4"))
        assertEquals(DownloadCategory.COMPRESSED, UrlClassifier.classifyCategory("backup.tar.gz"))
        assertEquals(DownloadCategory.PROGRAM, UrlClassifier.classifyCategory("app-release.apk"))
        assertEquals(DownloadCategory.DOCUMENT, UrlClassifier.classifyCategory("report.pdf"))
        assertEquals(DownloadCategory.AUDIO, UrlClassifier.classifyCategory("track.flac"))
        assertTrue(UrlClassifier.formatBytes(1024L * 1024L).contains("1.00 MB"))
    }

    @Test
    fun classifiesMusicPlatformsAsAudioFirst() {
        val musicUrls = listOf(
            "https://soundcloud.com/artist/track-name",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
            "https://artist.bandcamp.com/track/song"
        )
        for (url in musicUrls) {
            assertEquals(DownloadSourceType.SOCIAL_MEDIA, UrlClassifier.classifySource(url))
            assertTrue("Expected audio-first for $url", UrlClassifier.isAudioFirstUrl(url))
        }
        assertTrue(UrlClassifier.isSpotifyUrl("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"))
        assertTrue(!UrlClassifier.isAudioFirstUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test
    fun resolvesArtistAndTitleFromTrackPageHtml() {
        val dirtyUrl = "https://open.spotify.com/track/0OnWu3G0i9Kg4Mqha5QvvH?si=abc&utm_source=copy-link"
        assertEquals("0OnWu3G0i9Kg4Mqha5QvvH", SocialMediaEngine.extractSpotifyTrackId(dirtyUrl))
        assertEquals(
            "https://open.spotify.com/track/0OnWu3G0i9Kg4Mqha5QvvH",
            SocialMediaEngine.cleanSpotifyTrackUrl(dirtyUrl)
        )

        val htmlWithTitle = """
            <html><head>
            <title>Be Alright - song and lyrics by IVE | Spotify</title>
            </head></html>
        """.trimIndent()
        assertEquals("IVE - Be Alright", SocialMediaEngine.parseTrackPageHtmlQuery(htmlWithTitle))

        val htmlWithReversedMeta = """
            <html><head>
            <meta content="Be Alright" property="og:title"/>
            <meta content="IVE · Song · 2025" property="og:description"/>
            </head></html>
        """.trimIndent()
        assertEquals("IVE - Be Alright", SocialMediaEngine.parseTrackPageHtmlQuery(htmlWithReversedMeta))
    }
}

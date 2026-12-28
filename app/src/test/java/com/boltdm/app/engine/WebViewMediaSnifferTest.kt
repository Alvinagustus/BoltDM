package com.boltdm.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewMediaSnifferTest {

    @Test
    fun prioritizesMasterHlsAndHdMp4AndBlocksAdsAndImages() {
        val masterHls = WebViewMediaSniffer.scoreMediaUrl("https://cdn.site.com/stream/master.m3u8?token=abc")
        val hdMp4 = WebViewMediaSniffer.scoreMediaUrl("https://cdn.site.com/video_1080p.mp4")
        val audio = WebViewMediaSniffer.scoreMediaUrl("https://cdn.site.com/track.m4a")
        val adUrl = WebViewMediaSniffer.scoreMediaUrl("https://googleads.g.doubleclick.net/video.mp4")
        val thumb = WebViewMediaSniffer.scoreMediaUrl("https://cdn.site.com/thumb_preview.jpg")

        assertEquals(100, masterHls)
        assertTrue(hdMp4 >= 90)
        assertTrue(audio in 50..80)
        assertEquals(0, adUrl)
        assertEquals(0, thumb)
    }
}

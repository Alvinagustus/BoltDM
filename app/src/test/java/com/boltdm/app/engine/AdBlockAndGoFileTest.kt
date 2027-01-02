package com.boltdm.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockAndGoFileTest {

    @Test
    fun blocksAdAndPopunderDomainsWhileAllowingLegitimateSites() {
        assertTrue(AdBlockFilter.isBlockedAdUrl("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"))
        assertTrue(AdBlockFilter.isBlockedAdUrl("https://sub.doubleclick.net/gampad/ads"))
        assertTrue(AdBlockFilter.isBlockedAdUrl("https://cdn.popads.net/pop.js"))
        assertTrue(AdBlockFilter.isBlockedAdUrl("https://example.com/static/popunder.js"))

        assertFalse(AdBlockFilter.isBlockedAdUrl("https://gofile.io/d/F8pioaRW"))
        assertFalse(AdBlockFilter.isBlockedAdUrl("https://store1.gofile.io/download/web/abc/movie.mp4"))
        assertFalse(AdBlockFilter.isBlockedAdUrl("https://github.com/Alvinagustus/BoltDM"))
    }

    @Test
    fun detectsSniffableDownloadUrlsAndNormalizesAddressInput() {
        assertTrue(AdBlockFilter.isSniffableDownloadUrl("https://store2.gofile.io/download/web/12345/archive.zip"))
        assertTrue(AdBlockFilter.isSniffableDownloadUrl("https://cdn.site.com/video/episode.mp4?token=abc"))
        assertTrue(AdBlockFilter.isSniffableDownloadUrl("https://cdn.site.com/hls/master.m3u8"))
        assertFalse(AdBlockFilter.isSniffableDownloadUrl("https://cdn.site.com/assets/style.css"))
        assertFalse(AdBlockFilter.isSniffableDownloadUrl("https://doubleclick.net/video/ad.mp4"))

        assertEquals("https://gofile.io/d/F8pioaRW", AdBlockFilter.normalizeAddressInput("gofile.io/d/F8pioaRW"))
        assertEquals("https://gofile.io/d/F8pioaRW", AdBlockFilter.normalizeAddressInput("https://gofile.io/d/F8pioaRW"))
        assertTrue(AdBlockFilter.normalizeAddressInput("sample mp4 video").startsWith("https://duckduckgo.com/?q="))
    }

    @Test
    fun detectsGoFileFolderLinksAndExtractsContentId() {
        assertTrue(GoFileResolver.isGoFileUrl("https://gofile.io/d/F8pioaRW"))
        assertEquals("F8pioaRW", GoFileResolver.extractContentId("https://gofile.io/d/F8pioaRW"))
        assertFalse(GoFileResolver.isGoFileUrl("https://gofile.io/"))
        assertFalse(GoFileResolver.isGoFileUrl("https://example.com/d/F8pioaRW"))
    }
}

package com.boltdm.app.player

import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.model.DownloadCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPlaybackControllerTest {

    @Test
    fun formatsTimestampsCorrectly() {
        assertEquals("0:00", MediaPlaybackController.formatTimeMs(0L))
        assertEquals("0:45", MediaPlaybackController.formatTimeMs(45_000L))
        assertEquals("3:05", MediaPlaybackController.formatTimeMs(185_000L))
        assertEquals("1:02:03", MediaPlaybackController.formatTimeMs(3_723_000L))
    }

    @Test
    fun identifiesPlayableVideoAndAudioItems() {
        val video = DownloadEntity(url = "https://x.com/a.mp4", fileName = "a.mp4", savePath = "/tmp/a.mp4", category = DownloadCategory.VIDEO)
        val audio = DownloadEntity(url = "https://x.com/b.mp3", fileName = "b.mp3", savePath = "/tmp/b.mp3", category = DownloadCategory.AUDIO)
        val pdf = DownloadEntity(url = "https://x.com/c.pdf", fileName = "c.pdf", savePath = "/tmp/c.pdf", category = DownloadCategory.DOCUMENT)

        assertTrue(MediaPlaybackController.isPlayableMedia(video))
        assertTrue(MediaPlaybackController.isVideoFile(video))
        assertTrue(MediaPlaybackController.isPlayableMedia(audio))
        assertFalse(MediaPlaybackController.isVideoFile(audio))
        assertFalse(MediaPlaybackController.isPlayableMedia(pdf))
    }
}

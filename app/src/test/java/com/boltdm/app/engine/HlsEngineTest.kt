package com.boltdm.app.engine

import com.boltdm.app.data.model.VideoQualityPreset
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HlsEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesMasterAndMediaPlaylists() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720
            mid/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            high/index.m3u8
        """.trimIndent()

        val parsed = HlsParser.parse(master, "https://cdn.example.com/hls/master.m3u8")
        assertTrue(parsed is HlsPlaylist.Master)
        val variants = (parsed as HlsPlaylist.Master).variants
        assertEquals(3, variants.size)
        assertEquals("https://cdn.example.com/hls/high/index.m3u8", variants[2].url)
        assertEquals(1080, variants[2].height)
    }

    @Test
    fun downloadsAndMergesHlsSegmentsInParallel() = runBlocking {
        val seg0 = "SEGMENT_ZERO_DATA_".repeat(100).toByteArray()
        val seg1 = "SEGMENT_ONE_DATA__".repeat(100).toByteArray()
        val seg2 = "SEGMENT_TWO_DATA__".repeat(100).toByteArray()

        val masterBody = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1280x720
            720p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080
            1080p.m3u8
        """.trimIndent()

        val mediaBody = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg0.ts
            #EXTINF:6.0,
            seg1.ts
            #EXTINF:6.0,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/master.m3u8" -> MockResponse().setResponseCode(200).setBody(masterBody)
                "/720p.m3u8" -> MockResponse().setResponseCode(200).setBody(mediaBody)
                "/seg0.ts" -> MockResponse().setResponseCode(200).setBody(Buffer().write(seg0))
                "/seg1.ts" -> MockResponse().setResponseCode(200).setBody(Buffer().write(seg1))
                "/seg2.ts" -> MockResponse().setResponseCode(200).setBody(Buffer().write(seg2))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        try {
            val engine = HlsStreamEngine()
            val outFile = File(tempFolder.root, "stream.ts")
            val workDir = File(tempFolder.root, "hls_work")
            var mergedCalled = false

            engine.download(
                url = server.url("/master.m3u8").toString(),
                outputFile = outFile,
                tempDir = workDir,
                threadCount = 3,
                qualityPreset = VideoQualityPreset.P720,
                listener = object : HlsDownloadListener {
                    override suspend fun onProgress(
                        downloadedBytes: Long,
                        estimatedTotalBytes: Long,
                        speedBytesPerSec: Long,
                        etaSeconds: Long,
                        progressPercent: Float,
                        statusDetail: String
                    ) {}

                    override suspend fun onMerging() {
                        mergedCalled = true
                    }
                }
            )

            assertTrue(mergedCalled)
            assertArrayEquals(seg0 + seg1 + seg2, outFile.readBytes())
        } finally {
            server.shutdown()
        }
    }
}

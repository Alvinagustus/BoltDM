package com.boltdm.app.engine

import com.boltdm.app.data.db.SegmentEntity
import com.boltdm.app.data.model.SegmentStatus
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
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class MultiThreadDirectEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun multiThreadedRangeDownloadProducesExactPayload() = runBlocking {
        val payloadSize = 512 * 1024 // 512 KB (> MIN_SPLIT_SIZE_BYTES)
        val payload = Random(42).nextBytes(payloadSize)
        val rangeRequests = AtomicInteger(0)

        val server = MockWebServer()
        server.dispatcher = rangeAwareDispatcher(payload, rangeRequests)
        server.start()

        try {
            val engine = MultiThreadDirectEngine()
            val outFile = File(tempFolder.root, "multi.bin")
            var segmentsCreated = 0

            engine.download(
                downloadId = 1L,
                url = server.url("/multi.bin").toString(),
                outputFile = outFile,
                threadCount = 4,
                existingSegments = emptyList(),
                listener = object : DirectDownloadListener {
                    override suspend fun onSegmentsReady(segments: List<SegmentEntity>) {
                        segmentsCreated = segments.size
                    }
                }
            )

            assertEquals(4, segmentsCreated)
            assertTrue("Expected at least 4 HTTP Range requests", rangeRequests.get() >= 4)
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun resumeContinuesFromSavedSegmentOffsets() = runBlocking {
        val payloadSize = 512 * 1024
        val payload = Random(99).nextBytes(payloadSize)
        val rangeRequests = AtomicInteger(0)

        val server = MockWebServer()
        server.dispatcher = rangeAwareDispatcher(payload, rangeRequests)
        server.start()

        try {
            val outFile = File(tempFolder.root, "resumed.bin")
            val segments = MultiThreadDirectEngine.buildSegments(2L, payloadSize.toLong(), 4)

            // Pre-populate file as if seg 0 completed, seg 1 half-done, seg 2 & 3 pending
            RandomAccessFile(outFile, "rw").use { raf ->
                raf.setLength(payloadSize.toLong())
                val s0 = segments[0]
                raf.seek(s0.startByte)
                raf.write(payload, s0.startByte.toInt(), s0.totalBytes.toInt())

                val s1 = segments[1]
                val half = (s1.totalBytes / 2).toInt()
                raf.seek(s1.startByte)
                raf.write(payload, s1.startByte.toInt(), half)
            }

            val savedSegments = listOf(
                segments[0].copy(downloadedBytes = segments[0].totalBytes, status = SegmentStatus.COMPLETED),
                segments[1].copy(downloadedBytes = segments[1].totalBytes / 2, status = SegmentStatus.PAUSED),
                segments[2].copy(downloadedBytes = 0L, status = SegmentStatus.PAUSED),
                segments[3].copy(downloadedBytes = 0L, status = SegmentStatus.PENDING)
            )

            val engine = MultiThreadDirectEngine()
            engine.download(
                downloadId = 2L,
                url = server.url("/resumed.bin").toString(),
                outputFile = outFile,
                threadCount = 4,
                existingSegments = savedSegments,
                listener = object : DirectDownloadListener {}
            )

            // Segment 0 was already completed, so only 3 range GETs should have been needed
            assertEquals(3, rangeRequests.get())
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fallsBackToSingleStreamWhenRangeUnsupported() = runBlocking {
        val payload = Random(7).nextBytes(64 * 1024)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.method == "HEAD") {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                        .addHeader("Accept-Ranges", "none")
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Length", payload.size.toString())
                        .setBody(Buffer().write(payload))
                }
            }
        }
        server.start()

        try {
            val engine = MultiThreadDirectEngine()
            val outFile = File(tempFolder.root, "single.bin")
            var segmentsCount = 0

            engine.download(
                downloadId = 3L,
                url = server.url("/single.bin").toString(),
                outputFile = outFile,
                threadCount = 8,
                existingSegments = emptyList(),
                listener = object : DirectDownloadListener {
                    override suspend fun onSegmentsReady(segments: List<SegmentEntity>) {
                        segmentsCount = segments.size
                    }
                }
            )

            assertEquals(1, segmentsCount)
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            server.shutdown()
        }
    }

    private fun rangeAwareDispatcher(payload: ByteArray, rangeCounter: AtomicInteger): Dispatcher {
        return object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("Content-Length", payload.size.toString())
                        .addHeader("Content-Type", "application/octet-stream")
                }

                val rangeHeader = request.getHeader("Range")
                if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                    rangeCounter.incrementAndGet()
                    val parts = rangeHeader.removePrefix("bytes=").split("-")
                    val start = parts[0].toInt()
                    val end = parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.toInt() ?: (payload.size - 1)
                    val slice = payload.copyOfRange(start, end + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .addHeader("Content-Length", slice.size.toString())
                        .setBody(Buffer().write(slice))
                }

                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Length", payload.size.toString())
                    .setBody(Buffer().write(payload))
            }
        }
    }
}

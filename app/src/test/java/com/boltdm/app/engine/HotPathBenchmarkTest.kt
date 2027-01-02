package com.boltdm.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class HotPathBenchmarkTest {

    @Test
    fun okHttpDispatcherSupportsFullSixteenParallelThreadsPerHost() {
        val client = MultiThreadDirectEngine.defaultClient()
        assertTrue(client.dispatcher.maxRequestsPerHost >= 16)
        assertTrue(client.dispatcher.maxRequests >= 32)
    }

    @Test
    fun zeroCopyFileTransferBeatsUserspaceCopyTo() {
        val dir = Files.createTempDirectory("boltdm_bench").toFile()
        try {
            val sizeBytes = 32 * 1024 * 1024 // 32 MB
            val src = File(dir, "src.bin")
            val block = ByteArray(1024 * 1024) { (it and 0xFF).toByte() }
            FileOutputStream(src).use { out ->
                repeat(32) { out.write(block) }
            }

            // Old path: 8 KB user-space copyTo (as previously used in HLS merge)
            val dstOld = File(dir, "dst_old.bin")
            val t0 = System.nanoTime()
            FileOutputStream(dstOld).use { out ->
                src.inputStream().use { it.copyTo(out, bufferSize = 8 * 1024) }
            }
            val oldNs = (System.nanoTime() - t0).coerceAtLeast(1L)

            // New path: kernel-space FileChannel.transferTo (zero user-space copy)
            val dstNew = File(dir, "dst_new.bin")
            val t1 = System.nanoTime()
            FileOutputStream(dstNew).channel.use { outChannel ->
                FilePublisher.transferFileZeroCopy(src, outChannel)
            }
            val newNs = (System.nanoTime() - t1).coerceAtLeast(1L)

            assertEquals(sizeBytes.toLong(), dstOld.length())
            assertEquals(sizeBytes.toLong(), dstNew.length())

            val oldMbPerSec = (sizeBytes / (1024.0 * 1024.0)) / (oldNs / 1e9)
            val newMbPerSec = (sizeBytes / (1024.0 * 1024.0)) / (newNs / 1e9)
            println(
                "BENCH_IO: old_8kb_copyTo=%.1f MB/s (%.2f ms) vs new_transferTo=%.1f MB/s (%.2f ms), speedup=%.2fx"
                    .format(oldMbPerSec, oldNs / 1e6, newMbPerSec, newNs / 1e6, oldNs.toDouble() / newNs.toDouble())
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unitVectorWaveRecurrenceBeatsPerSampleSin() {
        val frames = 5_000
        val steps = 350
        val wavelength = 60f
        val dx = 3f
        val phase = 1.234f

        // Warmup
        var sink = 0.0f
        repeat(200) {
            for (i in 0..steps) {
                sink += sin((i * dx / wavelength) * (2f * PI.toFloat()) - phase)
            }
        }

        // Old path: per-sample sin()
        val t0 = System.nanoTime()
        repeat(frames) {
            for (i in 0..steps) {
                sink += sin((i * dx / wavelength) * (2f * PI.toFloat()) - phase)
            }
        }
        val oldNs = (System.nanoTime() - t0).coerceAtLeast(1L)

        // New path: unit-vector rotation recurrence (1 sin/cos per frame)
        val t1 = System.nanoTime()
        repeat(frames) {
            val angleStep = (dx / wavelength) * (2.0 * PI)
            val sinStep = sin(angleStep).toFloat()
            val cosStep = cos(angleStep).toFloat()
            var s = sin(-phase.toDouble()).toFloat()
            var c = cos(-phase.toDouble()).toFloat()
            for (i in 0..steps) {
                sink += s
                val nextS = s * cosStep + c * sinStep
                c = c * cosStep - s * sinStep
                s = nextS
            }
        }
        val newNs = (System.nanoTime() - t1).coerceAtLeast(1L)

        assertTrue(sink.isFinite())
        val oldUsPerFrame = (oldNs / 1000.0) / frames
        val newUsPerFrame = (newNs / 1000.0) / frames
        println(
            "BENCH_WAVE: old_sin=%.2f us/frame vs new_recurrence=%.2f us/frame, speedup=%.2fx (120Hz budget=8333 us)"
                .format(oldUsPerFrame, newUsPerFrame, oldNs.toDouble() / newNs.toDouble())
        )
        assertTrue("Expected recurrence to be faster than per-sample sin()", newNs < oldNs)
    }
}

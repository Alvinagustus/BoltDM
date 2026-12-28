package com.boltdm.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEqualizerEngineTest {

    @Test
    fun formatsBandFrequenciesAndInterpolatesPresets() {
        assertEquals("60Hz", AudioEqualizerEngine.formatFreq(60))
        assertEquals("910Hz", AudioEqualizerEngine.formatFreq(910))
        assertEquals("3.6k", AudioEqualizerEngine.formatFreq(3600))
        assertEquals("14k", AudioEqualizerEngine.formatFreq(14000))

        val bassPreset = EqPreset.BASS_BOOST.gainsDb
        val lowGain = AudioEqualizerEngine.interpolatePresetGain(bassPreset, 0, 5)
        val highGain = AudioEqualizerEngine.interpolatePresetGain(bassPreset, 4, 5)
        assertTrue(lowGain > highGain)
        assertEquals(6f, lowGain, 0.01f)
    }

    @Test
    fun formatsAudioQualityBadgeCorrectly() {
        val meta = AudioTrackMetadata(
            title = "Paper Moons",
            artist = "Mira Solen",
            album = "Night",
            durationMs = 203_000L,
            codec = "FLAC",
            bitrateKbps = 1411,
            sampleRateHz = 48000,
            artwork = null,
            dominantColorArgb = 0xFF8E244D.toInt()
        )
        assertEquals("FLAC · 48 kHz · 1411 kbps", meta.qualityBadge)
    }
}

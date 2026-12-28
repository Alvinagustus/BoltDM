package com.boltdm.app.player

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class EqBand(
    val index: Int,
    val centerFreqHz: Int,
    val label: String,
    val gainDb: Float // -12f .. +12f
)

enum class EqPreset(val label: String, val gainsDb: List<Float>) {
    FLAT("Flat", listOf(0f, 0f, 0f, 0f, 0f)),
    BASS_BOOST("Bass Boost", listOf(6f, 4f, 0f, 0f, 1f)),
    TREBLE_BOOST("Treble Boost", listOf(0f, 0f, 1f, 4.5f, 6.5f)),
    VOCAL("Vocal", listOf(-2f, 1f, 4.5f, 3.5f, 0.5f)),
    ROCK("Rock", listOf(4.5f, 2f, -1f, 3f, 5f)),
    POP("Pop", listOf(-1f, 2.5f, 4f, 2f, -1f)),
    JAZZ("Jazz", listOf(3f, 1f, -1.5f, 2f, 4f)),
    CLASSICAL("Classical", listOf(4f, 2f, 0f, 2.5f, 4.5f)),
    ELECTRONIC("Electronic", listOf(5.5f, 3.5f, 0f, 2.5f, 5f)),
    CUSTOM("Custom", listOf(0f, 0f, 0f, 0f, 0f))
}

data class EqualizerState(
    val enabled: Boolean = false,
    val selectedPreset: EqPreset = EqPreset.FLAT,
    val bands: List<EqBand> = defaultBands(),
    val minDb: Float = -12f,
    val maxDb: Float = 12f,
    val bassBoostStrength: Float = 0f,  // 0f..1f
    val virtualizerStrength: Float = 0f // 0f..1f
) {
    companion object {
        fun defaultBands(): List<EqBand> = listOf(
            EqBand(0, 60, "60 Hz", 0f),
            EqBand(1, 230, "230 Hz", 0f),
            EqBand(2, 910, "910 Hz", 0f),
            EqBand(3, 3600, "3.6 kHz", 0f),
            EqBand(4, 14000, "14 kHz", 0f)
        )
    }
}

/**
 * Hardware Android AudioEffect Equalizer + BassBoost + Virtualizer controller
 * with session-safe AudioEffect lifecycle management.
 */
class AudioEqualizerEngine {

    private var sessionId: Int = 0
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null

    private val _state = MutableStateFlow(EqualizerState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    fun attachToSession(newSessionId: Int) {
        if (newSessionId <= 0) return
        if (sessionId == newSessionId && equalizer != null) {
            applyAllToHardware()
            return
        }
        releaseEffects()
        sessionId = newSessionId

        runCatching {
            val eq = Equalizer(0, newSessionId)
            equalizer = eq

            val bandCount = eq.numberOfBands.toInt().coerceAtLeast(1)
            val range = eq.bandLevelRange
            val minDb = (range[0] / 100f).coerceIn(-15f, -6f)
            val maxDb = (range[1] / 100f).coerceIn(6f, 15f)
            val prevGains = _state.value.bands

            val hwBands = (0 until bandCount).map { idx ->
                val hz = eq.getCenterFreq(idx.toShort()) / 1000
                val prevGain = prevGains.getOrNull(idx)?.gainDb?.coerceIn(minDb, maxDb) ?: 0f
                EqBand(
                    index = idx,
                    centerFreqHz = hz,
                    label = formatFreq(hz),
                    gainDb = prevGain
                )
            }

            _state.update {
                it.copy(
                    bands = hwBands,
                    minDb = minDb,
                    maxDb = maxDb
                )
            }
        }

        runCatching { bassBoost = BassBoost(0, newSessionId) }
        runCatching {
            @Suppress("DEPRECATION")
            virtualizer = Virtualizer(0, newSessionId)
        }

        applyAllToHardware()
    }

    fun setEnabled(enabled: Boolean) {
        _state.update { it.copy(enabled = enabled) }
        applyAllToHardware()
    }

    fun applyPreset(preset: EqPreset) {
        if (preset == EqPreset.CUSTOM) return
        _state.update { current ->
            val updated = current.bands.mapIndexed { idx, band ->
                val target = interpolatePresetGain(preset.gainsDb, idx, current.bands.size)
                    .coerceIn(current.minDb, current.maxDb)
                band.copy(gainDb = target)
            }
            current.copy(
                enabled = true,
                selectedPreset = preset,
                bands = updated
            )
        }
        applyAllToHardware()
    }

    fun setBandGain(bandIndex: Int, gainDb: Float) {
        _state.update { current ->
            val clamped = gainDb.coerceIn(current.minDb, current.maxDb)
            val updated = current.bands.map { band ->
                if (band.index == bandIndex) band.copy(gainDb = clamped) else band
            }
            current.copy(
                enabled = true,
                selectedPreset = EqPreset.CUSTOM,
                bands = updated
            )
        }
        applyAllToHardware()
    }

    fun setBassBoost(strength: Float) {
        _state.update { it.copy(enabled = true, bassBoostStrength = strength.coerceIn(0f, 1f)) }
        applyAllToHardware()
    }

    fun setVirtualizer(strength: Float) {
        _state.update { it.copy(enabled = true, virtualizerStrength = strength.coerceIn(0f, 1f)) }
        applyAllToHardware()
    }

    fun reset() {
        _state.update { current ->
            current.copy(
                selectedPreset = EqPreset.FLAT,
                bands = current.bands.map { it.copy(gainDb = 0f) },
                bassBoostStrength = 0f,
                virtualizerStrength = 0f
            )
        }
        applyAllToHardware()
    }

    private fun applyAllToHardware() {
        val s = _state.value
        runCatching {
            equalizer?.let { eq ->
                eq.enabled = s.enabled
                if (s.enabled) {
                    s.bands.forEach { band ->
                        val millibels = (band.gainDb * 100f).toInt().toShort()
                        eq.setBandLevel(band.index.toShort(), millibels)
                    }
                }
            }
        }
        runCatching {
            bassBoost?.let { bb ->
                bb.enabled = s.enabled && s.bassBoostStrength > 0.01f
                if (bb.strengthSupported) {
                    bb.setStrength((s.bassBoostStrength * 1000f).toInt().toShort())
                }
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            virtualizer?.let { virt ->
                virt.enabled = s.enabled && s.virtualizerStrength > 0.01f
                if (virt.strengthSupported) {
                    virt.setStrength((s.virtualizerStrength * 1000f).toInt().toShort())
                }
            }
        }
    }

    fun releaseEffects() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching {
            @Suppress("DEPRECATION")
            virtualizer?.release()
        }
        equalizer = null
        bassBoost = null
        virtualizer = null
    }

    companion object {
        fun formatFreq(hz: Int): String = when {
            hz >= 1000 -> {
                val khz = hz / 1000f
                if (hz % 1000 == 0) "${hz / 1000}k" else String.format(java.util.Locale.US, "%.1fk", khz)
            }
            else -> "${hz}Hz"
        }

        fun interpolatePresetGain(presetGains: List<Float>, bandIndex: Int, totalBands: Int): Float {
            if (presetGains.isEmpty()) return 0f
            if (totalBands <= 1) return presetGains.first()
            val pos = bandIndex.toFloat() * (presetGains.size - 1) / (totalBands - 1)
            val low = pos.toInt().coerceIn(0, presetGains.lastIndex)
            val high = (low + 1).coerceIn(0, presetGains.lastIndex)
            val frac = pos - low
            return presetGains[low] * (1f - frac) + presetGains[high] * frac
        }
    }
}

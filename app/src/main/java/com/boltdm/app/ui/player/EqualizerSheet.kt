package com.boltdm.app.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boltdm.app.player.AudioEqualizerEngine
import com.boltdm.app.player.EqBand
import com.boltdm.app.player.EqPreset
import com.boltdm.app.ui.components.AppleInsetGroup
import com.boltdm.app.ui.components.AppleSwitch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Hardware Equalizer Sheet:
 * - Hero EQ Card with active preset name, master toggle, and live cubic-Bezier EQ Curve Graph
 * - Scrollable Preset chips (Flat, Bass Boost, Treble Boost, Vocal, Rock, Pop, Jazz, Classical, Electronic)
 * - Per-band hardware dB sliders + Bass Boost + 3D Virtualizer
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerSheet(
    equalizerEngine: AudioEqualizerEngine,
    onDismiss: () -> Unit
) {
    val eqState by equalizerEngine.state.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val eqAccentMint = Color(0xFF9CD8A5)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Equalizer",
                    style = MaterialTheme.typography.displaySmall
                )
                IconButton(onClick = equalizerEngine::reset) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Reset Equalizer",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Hero EQ Curve Card
            AppleInsetGroup {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = eqState.selectedPreset.label,
                                style = MaterialTheme.typography.headlineSmall
                            )
                            Text(
                                text = "${eqState.bands.size} bands · Hardware AudioEffect DSP",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AppleSwitch(
                            checked = eqState.enabled,
                            onCheckedChange = equalizerEngine::setEnabled
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Live EQ Curve Graph (+12 / 0 / -12 dB)
                    EqResponseCurveCanvas(
                        bands = eqState.bands,
                        minDb = eqState.minDb,
                        maxDb = eqState.maxDb,
                        enabled = eqState.enabled,
                        accentColor = eqAccentMint,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(126.dp)
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        eqState.bands.forEach { band ->
                            Text(
                                text = band.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Preset Chips Row
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Presets",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 4.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EqPreset.entries.filter { it != EqPreset.CUSTOM }.forEach { preset ->
                        val selected = eqState.selectedPreset == preset && eqState.enabled
                        FilterChip(
                            selected = selected,
                            onClick = { equalizerEngine.applyPreset(preset) },
                            label = { Text(preset.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = eqAccentMint.copy(alpha = 0.24f),
                                selectedLabelColor = MaterialTheme.colorScheme.onSurface
                            )
                        )
                    }
                }
            }

            // Per-Band Frequency Sliders
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Bands",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 4.dp)
                )
                AppleInsetGroup {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        eqState.bands.forEachIndexed { idx, band ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = band.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(52.dp)
                                )
                                Slider(
                                    value = band.gainDb,
                                    onValueChange = { equalizerEngine.setBandGain(band.index, it) },
                                    valueRange = eqState.minDb..eqState.maxDb,
                                    colors = SliderDefaults.colors(
                                        thumbColor = if (eqState.enabled) eqAccentMint else MaterialTheme.colorScheme.onSurfaceVariant,
                                        activeTrackColor = if (eqState.enabled) eqAccentMint else MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                val sign = if (band.gainDb > 0.05f) "+" else ""
                                Text(
                                    text = "$sign${String.format(Locale.US, "%.1f", band.gainDb)} dB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (eqState.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(54.dp)
                                )
                            }
                            if (idx < eqState.bands.lastIndex) {
                                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                    }
                }
            }

            // Bass Boost & 3D Virtualizer
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Spatial & Bass",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 4.dp)
                )
                AppleInsetGroup {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Bass Boost", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${(eqState.bassBoostStrength * 100).roundToInt()}%",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = eqAccentMint
                            )
                        }
                        Slider(
                            value = eqState.bassBoostStrength,
                            onValueChange = equalizerEngine::setBassBoost,
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(thumbColor = eqAccentMint, activeTrackColor = eqAccentMint)
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("3D Surround Virtualizer", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${(eqState.virtualizerStrength * 100).roundToInt()}%",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = eqAccentMint
                            )
                        }
                        Slider(
                            value = eqState.virtualizerStrength,
                            onValueChange = equalizerEngine::setVirtualizer,
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(thumbColor = eqAccentMint, activeTrackColor = eqAccentMint)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EqResponseCurveCanvas(
    bands: List<EqBand>,
    minDb: Float,
    maxDb: Float,
    enabled: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val curveColor = if (enabled) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    val gridColor = MaterialTheme.colorScheme.outline

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 12.dp, vertical = 14.dp)
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val midY = h / 2f

            // Dashed 0 dB center line
            drawLine(
                color = gridColor,
                start = Offset(0f, midY),
                end = Offset(w, midY),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
            )
            // +12 / -12 subtle guide lines
            drawLine(color = gridColor.copy(alpha = 0.4f), start = Offset(0f, 4f), end = Offset(w, 4f), strokeWidth = 1f)
            drawLine(color = gridColor.copy(alpha = 0.4f), start = Offset(0f, h - 4f), end = Offset(w, h - 4f), strokeWidth = 1f)

            if (bands.size < 2) return@Canvas

            val range = (maxDb - minDb).coerceAtLeast(1f)
            val points = bands.mapIndexed { idx, band ->
                val x = (idx.toFloat() / (bands.size - 1)) * w
                val norm = ((band.gainDb - minDb) / range).coerceIn(0f, 1f)
                val y = h - (norm * (h - 16f) + 8f)
                Offset(x, y)
            }

            val linePath = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 0 until points.lastIndex) {
                    val p0 = points[i]
                    val p1 = points[i + 1]
                    val cx = (p0.x + p1.x) / 2f
                    cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                }
            }

            val fillPath = Path().apply {
                addPath(linePath)
                lineTo(points.last().x, h)
                lineTo(points.first().x, h)
                close()
            }

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(curveColor.copy(alpha = 0.28f), Color.Transparent)
                )
            )

            drawPath(
                path = linePath,
                color = curveColor,
                style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round)
            )

            points.forEach { pt ->
                drawCircle(color = Color.Black.copy(alpha = 0.35f), radius = 6.dp.toPx(), center = pt)
                drawCircle(color = curveColor, radius = 4.2.dp.toPx(), center = pt)
            }
        }
    }
}

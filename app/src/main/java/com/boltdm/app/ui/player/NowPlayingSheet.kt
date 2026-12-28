package com.boltdm.app.ui.player

import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.boltdm.app.player.AudioEqualizerEngine
import com.boltdm.app.player.MediaPlaybackController
import com.boltdm.app.player.PlaybackRepeatMode
import com.boltdm.app.player.PlaybackState
import com.boltdm.app.ui.components.AnimatedEqualizerBars
import com.boltdm.app.ui.components.bounceClick
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Audiophile Now Playing Sheet:
 * - Dynamic dominant-color ambient gradient sampled from the track's own embedded album artwork
 * - Swipe left/right on cover art to skip tracks + Apple pause-scale spring animation
 * - Real metadata (Title, Artist, Album) + Audio Quality Badge (FLAC · 48 kHz · 1411 kbps)
 * - Animated Wavy Progress Scrubber
 * - Wide-pill Play/Pause + rounded Prev/Next transport controls + inline Volume slider
 * - Built-in Equalizer button (launches live EQ Curve sheet), Sleep Timer, Speed, Shuffle, Repeat, Queue
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingSheet(
    state: PlaybackState,
    equalizerEngine: AudioEqualizerEngine,
    onDismiss: () -> Unit,
    onSwitchToVideo: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onCycleSpeed: () -> Unit,
    onSelectQueueIndex: (Int) -> Unit
) {
    val item = state.currentItem ?: return
    val meta = state.currentMetadata
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember(audioManager) { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volumeFrac by remember {
        mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat())
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sleepMinutes by remember { mutableIntStateOf(0) }
    var showEqualizer by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var artSwipeAccum by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(sleepMinutes, state.isPlaying) {
        if (sleepMinutes > 0 && state.isPlaying) {
            delay(sleepMinutes * 60_000L)
            if (state.isPlaying) onTogglePlayPause()
            sleepMinutes = 0
        }
    }

    val dominant = remember(meta?.dominantColorArgb) {
        Color(meta?.dominantColorArgb ?: 0xFF8E244D.toInt())
    }
    val softAccent = remember(dominant) { lerp(dominant, Color.White, 0.58f) }
    val deepBg = remember(dominant) { lerp(dominant, Color(0xFF0A0A0D), 0.78f) }

    val artworkScale by animateFloatAsState(
        targetValue = if (state.isPlaying) 1f else 0.90f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "player_art_scale"
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = deepBg,
        dragHandle = null
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            dominant.copy(alpha = 0.72f),
                            deepBg,
                            Color(0xFF0B0B0F)
                        )
                    )
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 14.dp)
                    .padding(bottom = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Top Header Bar (Dismiss, "Now Playing", Queue / Video switch)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Minimize",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    Text(
                        text = "Now Playing",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state.isVideo) {
                            IconButton(onClick = onSwitchToVideo) {
                                Icon(Icons.Rounded.VideoLibrary, contentDescription = "Video mode", tint = Color.White)
                            }
                        }
                        IconButton(onClick = { showQueue = !showQueue }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = "Queue",
                                tint = if (showQueue) softAccent else Color.White
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Large Cover Art Card (Swipe left/right to skip track!)
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            scaleX = artworkScale
                            scaleY = artworkScale
                        }
                        .shadow(26.dp, RoundedCornerShape(24.dp), clip = false)
                        .clip(RoundedCornerShape(24.dp))
                        .background(
                            Brush.linearGradient(listOf(dominant, lerp(dominant, Color(0xFF1C1C22), 0.5f)))
                        )
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { delta -> artSwipeAccum += delta },
                            onDragStopped = {
                                if (artSwipeAccum < -120f) onNext()
                                else if (artSwipeAccum > 120f) onPrevious()
                                artSwipeAccum = 0f
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = meta?.artwork
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = meta.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(96.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Real Track Title, Artist & Album Metadata
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = meta?.title ?: item.fileName.substringBeforeLast('.').ifBlank { item.fileName },
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    val artistLine = buildString {
                        append(meta?.artist ?: "Unknown Artist")
                        if (!meta?.album.isNullOrBlank()) {
                            append(" · ")
                            append(meta?.album)
                        }
                    }
                    Text(
                        text = artistLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.76f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Animated Wavy Progress Scrubber
                WavyProgressScrubber(
                    progress = state.progressFraction,
                    isPlaying = state.isPlaying,
                    accentColor = softAccent,
                    onSeekFraction = { frac ->
                        val target = (frac * state.durationMs.coerceAtLeast(1L)).toLong()
                        onSeekTo(target)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                )

                Spacer(modifier = Modifier.height(6.dp))

                // Timestamps + Audio Quality Badge Pill (FLAC · 48 kHz · 320 kbps)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = MediaPlaybackController.formatTimeMs(state.positionMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )

                    Surface(
                        color = Color.White.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(50)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = softAccent,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = meta?.qualityBadge ?: item.fileName.substringAfterLast('.', "AUDIO").uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.90f)
                            )
                        }
                    }

                    Text(
                        text = MediaPlaybackController.formatTimeMs(state.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Wide-Pill Transport Controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 72.dp, height = 56.dp)
                            .bounceClick(0.92f, onPrevious)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(28.dp))
                    }

                    Box(
                        modifier = Modifier
                            .size(width = 112.dp, height = 56.dp)
                            .bounceClick(0.92f, onTogglePlayPause)
                            .clip(RoundedCornerShape(28.dp))
                            .background(softAccent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            tint = Color(0xFF141418),
                            modifier = Modifier.size(32.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(width = 72.dp, height = 56.dp)
                            .bounceClick(0.92f, onNext)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Inline Volume Slider
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeDown,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.size(18.dp)
                    )
                    Slider(
                        value = volumeFrac,
                        onValueChange = { next ->
                            volumeFrac = next
                            audioManager.setStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                (next * maxVol).roundToInt(),
                                0
                            )
                        },
                        valueRange = 0f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = softAccent,
                            activeTrackColor = softAccent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Bottom Utility Action Dock: EQ, Shuffle, Repeat, Speed, Sleep
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PlayerActionTile(
                        active = equalizerEngine.state.value.enabled,
                        accent = softAccent,
                        onClick = { showEqualizer = true }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Rounded.Equalizer, contentDescription = "Equalizer", tint = Color.White, modifier = Modifier.size(18.dp))
                            Text("EQ", style = MaterialTheme.typography.labelMedium, color = Color.White)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerActionTile(
                            active = state.shuffleEnabled,
                            accent = softAccent,
                            onClick = onToggleShuffle
                        ) {
                            Icon(
                                Icons.Rounded.Shuffle,
                                contentDescription = "Shuffle",
                                tint = if (state.shuffleEnabled) softAccent else Color.White,
                                modifier = Modifier.padding(10.dp).size(19.dp)
                            )
                        }

                        PlayerActionTile(
                            active = state.repeatMode != PlaybackRepeatMode.OFF,
                            accent = softAccent,
                            onClick = onCycleRepeat
                        ) {
                            Icon(
                                imageVector = if (state.repeatMode == PlaybackRepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                contentDescription = "Repeat",
                                tint = if (state.repeatMode != PlaybackRepeatMode.OFF) softAccent else Color.White,
                                modifier = Modifier.padding(10.dp).size(19.dp)
                            )
                        }

                        PlayerActionTile(
                            active = state.playbackSpeed != 1.0f,
                            accent = softAccent,
                            onClick = onCycleSpeed
                        ) {
                            val lbl = if (state.playbackSpeed == 1.0f) "1x" else "${state.playbackSpeed}x"
                            Text(
                                text = lbl,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp)
                            )
                        }
                    }

                    PlayerActionTile(
                        active = sleepMinutes > 0,
                        accent = softAccent,
                        onClick = {
                            val opts = listOf(0, 15, 30, 60)
                            sleepMinutes = opts[(opts.indexOf(sleepMinutes) + 1) % opts.size]
                        }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Bedtime,
                                contentDescription = "Sleep timer",
                                tint = if (sleepMinutes > 0) softAccent else Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            if (sleepMinutes > 0) {
                                Text("${sleepMinutes}m", style = MaterialTheme.typography.labelSmall, color = softAccent)
                            }
                        }
                    }
                }

                // Expandable Up Next Queue
                AnimatedVisibility(visible = showQueue && state.queue.size > 1) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 18.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Up Next (${state.queue.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                        state.queue.forEachIndexed { idx, track ->
                            val isCurrent = idx == state.currentIndex
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .bounceClick(0.98f) { onSelectQueueIndex(idx) }
                                    .padding(vertical = 8.dp, horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isCurrent) {
                                    AnimatedEqualizerBars(color = softAccent, isPlaying = state.isPlaying)
                                } else {
                                    Icon(
                                        Icons.Rounded.MusicNote,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.6f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = track.fileName.substringBeforeLast('.').ifBlank { track.fileName },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isCurrent) softAccent else Color.White.copy(alpha = 0.88f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEqualizer) {
        EqualizerSheet(
            equalizerEngine = equalizerEngine,
            onDismiss = { showEqualizer = false }
        )
    }
}

@Composable
private fun PlayerActionTile(
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .bounceClick(0.92f, onClick)
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Animated wavy progress scrubber:
 * - Animated sine wave along the played segment while playing
 * - Flattens smoothly when paused
 * - Drag or tap anywhere to seek
 */
@Composable
fun WavyProgressScrubber(
    progress: Float,
    isPlaying: Boolean,
    accentColor: Color,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "wave_phase")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase_val"
    )
    val amplitude by animateFloatAsState(
        targetValue = if (isPlaying) 4.2f else 0f,
        animationSpec = tween(260),
        label = "wave_amp"
    )

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
    ) {
        val w = size.width
        val midY = size.height / 2f
        val thumbX = (progress.coerceIn(0f, 1f) * w)

        // Inactive remaining track
        drawLine(
            color = Color.White.copy(alpha = 0.25f),
            start = Offset(thumbX, midY),
            end = Offset(w, midY),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round
        )

        // Active wavy played track
        if (thumbX > 2f) {
            val wavePath = Path()
            val ampPx = amplitude.dp.toPx()
            val wavelength = 24.dp.toPx()
            val steps = (thumbX / 3f).toInt().coerceAtLeast(2)
            for (i in 0..steps) {
                val x = (i.toFloat() / steps) * thumbX
                val y = midY + sin((x / wavelength) * (2f * PI.toFloat()) - phase) * ampPx
                if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            drawPath(
                path = wavePath,
                color = accentColor,
                style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        // Crisp vertical pill thumb (vertical pill thumb)
        drawLine(
            color = Color.White,
            start = Offset(thumbX, midY - 7.dp.toPx()),
            end = Offset(thumbX, midY + 7.dp.toPx()),
            strokeWidth = 3.5.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

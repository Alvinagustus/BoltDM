package com.boltdm.app.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.rounded.Speed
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boltdm.app.player.AudioEqualizerEngine
import com.boltdm.app.player.MediaPlaybackController
import com.boltdm.app.player.PlaybackState
import com.boltdm.app.ui.components.AnimatedEqualizerBars
import com.boltdm.app.ui.components.bounceClick
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen Now Playing sheet:
 * - Animated dominant-color ambient gradient smoothly crossfading per track
 * - Interactive cover art with horizontal swipe-to-skip physics, tilt, haptic commit threshold,
 *   crossfade+grow on track change, and spring pause-scale animation
 * - Animated sliding title/artist with smooth marquee + tabular timestamps
 * - Hold-reactive tapered wavy progress scrubber with live scrub preview
 * - Centered Quality Badge + Playback Speed pill under the timeline
 * - Expressive press-squish 3-button transport bar with Play/Pause pill-to-squircle morphing
 * - Symmetrical 4-slot footer dock: Equalizer pill, connected Shuffle+Repeat pill group, Sleep Timer pill
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NowPlayingSheet(
    state: PlaybackState,
    positionMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,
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
    val eqState by equalizerEngine.state.collectAsState()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember(audioManager) { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volumeFrac by remember {
        mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat())
    }
    var isDraggingVolume by remember { mutableStateOf(false) }

    // Sync slider immediately when the user presses physical phone volume buttons
    DisposableEffect(context, audioManager, maxVol) {
        fun syncSystemVolume() {
            if (!isDraggingVolume) {
                val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                volumeFrac = (cur.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
            }
        }
        val volumeReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                syncSystemVolume()
            }
        }
        val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                syncSystemVolume()
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                volumeReceiver,
                IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
                ContextCompat.RECEIVER_EXPORTED
            )
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                contentObserver
            )
        }
        syncSystemVolume()
        onDispose {
            runCatching { context.unregisterReceiver(volumeReceiver) }
            runCatching { context.contentResolver.unregisterContentObserver(contentObserver) }
        }
    }

    val animatedVolumeFrac by animateFloatAsState(
        targetValue = volumeFrac,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 520f),
        label = "volume_sync"
    )

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sleepMinutes by remember { mutableIntStateOf(0) }
    var showEqualizer by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var scrubPreviewFraction by remember { mutableStateOf<Float?>(null) }
    var lastSkipDirection by remember { mutableIntStateOf(1) }

    LaunchedEffect(sleepMinutes, state.isPlaying) {
        if (sleepMinutes > 0 && state.isPlaying) {
            delay(sleepMinutes * 60_000L)
            if (state.isPlaying) onTogglePlayPause()
            sleepMinutes = 0
        }
    }

    // Smoothly morph ambient colors when switching tracks
    val targetDominant = Color(meta?.dominantColorArgb ?: 0xFF8E244D.toInt())
    val dominant by animateColorAsState(
        targetValue = targetDominant,
        animationSpec = tween(durationMillis = 450),
        label = "ambient_dominant"
    )
    val softAccent by animateColorAsState(
        targetValue = lerp(targetDominant, Color.White, 0.58f),
        animationSpec = tween(durationMillis = 450),
        label = "ambient_accent"
    )
    val deepBg by animateColorAsState(
        targetValue = lerp(targetDominant, Color(0xFF0A0A0D), 0.78f),
        animationSpec = tween(durationMillis = 450),
        label = "ambient_deep"
    )

    // Cover art spring scale & elevation on play/pause
    val artworkScale by animateFloatAsState(
        targetValue = if (state.isPlaying) 1f else 0.90f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessLow),
        label = "player_art_scale"
    )
    val artworkElevation by animateDpAsState(
        targetValue = if (state.isPlaying) 28.dp else 10.dp,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessLow),
        label = "player_art_elevation"
    )

    // Interactive horizontal swipe physics for the cover art
    val artOffsetX = remember(item.id) { Animatable(0f) }
    var crossedCommit by remember(item.id) { mutableStateOf(false) }
    val commitThresholdPx = with(density) { 88.dp.toPx() }
    val flyOutPx = with(density) { 360.dp.toPx() }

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
                            dominant.copy(alpha = 0.74f),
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
                    .padding(horizontal = 24.dp, vertical = 14.dp)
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
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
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

                // Interactive Cover Art with live swipe translation/tilt + track crossfade & grow
                val dragRatio = (artOffsetX.value / flyOutPx).coerceIn(-1f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            val dragScale = 1f - abs(dragRatio) * 0.06f
                            scaleX = artworkScale * dragScale
                            scaleY = artworkScale * dragScale
                            translationX = artOffsetX.value
                            rotationZ = dragRatio * 5.5f
                            alpha = (1f - abs(dragRatio) * 0.35f).coerceIn(0.45f, 1f)
                        }
                        .shadow(artworkElevation, RoundedCornerShape(24.dp), clip = false)
                        .clip(RoundedCornerShape(24.dp))
                        .background(
                            Brush.linearGradient(listOf(dominant, lerp(dominant, Color(0xFF1C1C22), 0.5f)))
                        )
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = rememberDraggableState { delta ->
                                val hasMultiple = state.queue.size > 1
                                val resistance = if (hasMultiple) 1f else 0.28f
                                val next = (artOffsetX.value + delta * resistance).coerceIn(-flyOutPx, flyOutPx)
                                scope.launch { artOffsetX.snapTo(next) }
                                val nowCrossed = hasMultiple && abs(next) >= commitThresholdPx
                                if (nowCrossed && !crossedCommit) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                crossedCommit = nowCrossed
                            },
                            onDragStopped = { velocity ->
                                val hasMultiple = state.queue.size > 1
                                val offset = artOffsetX.value
                                val commitNext = hasMultiple && (offset < -commitThresholdPx || (velocity < -650f && offset < -24f))
                                val commitPrev = hasMultiple && (offset > commitThresholdPx || (velocity > 650f && offset > 24f))
                                crossedCommit = false
                                scope.launch {
                                    when {
                                        commitNext -> {
                                            lastSkipDirection = 1
                                            artOffsetX.animateTo(-flyOutPx, tween(150))
                                            onNext()
                                            artOffsetX.snapTo(0f)
                                        }
                                        commitPrev -> {
                                            lastSkipDirection = -1
                                            artOffsetX.animateTo(flyOutPx, tween(150))
                                            onPrevious()
                                            artOffsetX.snapTo(0f)
                                        }
                                        else -> {
                                            artOffsetX.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.72f, stiffness = 460f)
                                            )
                                        }
                                    }
                                }
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = item.id to meta?.artwork,
                        transitionSpec = {
                            (fadeIn(tween(260)) + scaleIn(
                                initialScale = 0.94f,
                                animationSpec = spring(dampingRatio = 0.80f, stiffness = 420f)
                            )) togetherWith fadeOut(tween(180))
                        },
                        label = "cover_crossfade"
                    ) { (_, bmp) ->
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = meta?.title ?: item.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MusicNote,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(96.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Animated Track Title, Artist & Album with smooth horizontal slide & marquee
                val displayTitle = meta?.title ?: item.fileName.substringBeforeLast('.').ifBlank { item.fileName }
                val artistLine = buildString {
                    append(meta?.artist ?: "Unknown Artist")
                    if (!meta?.album.isNullOrBlank()) {
                        append(" · ")
                        append(meta?.album)
                    }
                }
                AnimatedContent(
                    targetState = Triple(item.id, displayTitle, artistLine),
                    transitionSpec = {
                        val dir = lastSkipDirection
                        (slideInHorizontally(
                            animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
                            initialOffsetX = { fullWidth -> (fullWidth * 0.22f * dir).roundToInt() }
                        ) + fadeIn(tween(220))) togetherWith (slideOutHorizontally(
                            animationSpec = tween(160),
                            targetOffsetX = { fullWidth -> (-fullWidth * 0.18f * dir).roundToInt() }
                        ) + fadeOut(tween(140)))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = "track_title_transition"
                ) { (_, title, subtitle) ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            maxLines = 1,
                            modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.76f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Hold-Reactive Tapered Wavy Progress Scrubber (isolated position stream)
                val livePositionMs by positionMsFlow.collectAsStateWithLifecycle()
                val liveProgressFraction = if (state.durationMs > 0L) {
                    (livePositionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                ExpressiveWavyScrubber(
                    progress = liveProgressFraction,
                    isPlaying = state.isPlaying,
                    accentColor = softAccent,
                    onPreviewFraction = { frac -> scrubPreviewFraction = frac },
                    onSeekFraction = { frac ->
                        val target = (frac * state.durationMs.coerceAtLeast(1L)).toLong()
                        onSeekTo(target)
                    }
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Timestamps (with live scrub preview) + Quality Badge + Speed Pill
                val shownPositionMs = scrubPreviewFraction?.let { frac ->
                    (frac * state.durationMs.coerceAtLeast(1L)).toLong()
                } ?: livePositionMs

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = MediaPlaybackController.formatTimeMs(shownPositionMs),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (scrubPreviewFraction != null) Color.White else Color.White.copy(alpha = 0.72f)
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(50)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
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
                                    color = Color.White.copy(alpha = 0.90f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // Playback speed pill beside quality badge so bottom dock stays 100% symmetrical
                        val speedActive = state.playbackSpeed != 1.0f
                        val speedBg by animateColorAsState(
                            targetValue = if (speedActive) softAccent.copy(alpha = 0.36f) else Color.White.copy(alpha = 0.12f),
                            animationSpec = tween(160),
                            label = "speed_pill_bg"
                        )
                        val speedLabel = if (state.playbackSpeed == 1.0f) "1x" else "${state.playbackSpeed}x"
                        Surface(
                            color = speedBg,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onCycleSpeed()
                                    }
                                )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Speed,
                                    contentDescription = "Playback speed",
                                    tint = if (speedActive) Color.White else softAccent,
                                    modifier = Modifier.size(13.dp)
                                )
                                GlyphSwap(targetState = speedLabel) { lbl ->
                                    Text(
                                        text = lbl,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontFeatureSettings = "tnum"
                                        ),
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = MediaPlaybackController.formatTimeMs(state.durationMs),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Expressive Press-Squish 3-Button Transport Bar (full content width)
                ExpressivePlaybackTransport(
                    isPlaying = state.isPlaying,
                    accentColor = softAccent,
                    onPrevious = {
                        lastSkipDirection = -1
                        onPrevious()
                    },
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = {
                        lastSkipDirection = 1
                        onNext()
                    }
                )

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
                        value = if (isDraggingVolume) volumeFrac else animatedVolumeFrac,
                        onValueChange = { next ->
                            isDraggingVolume = true
                            volumeFrac = next
                            audioManager.setStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                (next * maxVol).roundToInt(),
                                0
                            )
                        },
                        onValueChangeFinished = {
                            isDraggingVolume = false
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

                Spacer(modifier = Modifier.height(14.dp))

                // 100% Symmetrical 4-Slot Expressive Footer Dock:
                // [ Equalizer ]   [ Shuffle | Repeat ]   [ Sleep Timer ]
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val segmentWidth = min(56.dp, (maxWidth - 26.dp) / 4f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ExpressiveFooterPill(
                            active = eqState.enabled,
                            accentColor = softAccent,
                            width = segmentWidth,
                            onClick = { showEqualizer = true }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Equalizer,
                                contentDescription = "Equalizer",
                                tint = if (eqState.enabled) Color.White else Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        ConnectedModeToolbar(
                            shuffleEnabled = state.shuffleEnabled,
                            repeatMode = state.repeatMode,
                            accentColor = softAccent,
                            segmentWidth = segmentWidth,
                            onToggleShuffle = onToggleShuffle,
                            onCycleRepeat = onCycleRepeat
                        )

                        ExpressiveFooterPill(
                            active = sleepMinutes > 0,
                            accentColor = softAccent,
                            width = segmentWidth,
                            onClick = {
                                val opts = listOf(0, 15, 30, 60)
                                sleepMinutes = opts[(opts.indexOf(sleepMinutes) + 1) % opts.size]
                            }
                        ) {
                            GlyphSwap(targetState = sleepMinutes) { mins ->
                                if (mins > 0) {
                                    Text(
                                        text = "${mins}m",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontFeatureSettings = "tnum"
                                        ),
                                        color = Color.White
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Bedtime,
                                        contentDescription = "Sleep timer",
                                        tint = Color.White.copy(alpha = 0.85f),
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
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

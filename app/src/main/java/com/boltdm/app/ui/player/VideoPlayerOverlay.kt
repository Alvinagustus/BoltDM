package com.boltdm.app.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.boltdm.app.player.MediaPlaybackController
import com.boltdm.app.player.PlaybackRepeatMode
import com.boltdm.app.player.PlaybackState
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DragMode { NONE, BRIGHTNESS, VOLUME, SEEK }

/**
 * Full-featured built-in Video Player with translucent gesture HUD:
 * - Auto-landscape + manual orientation toggle + immersive fullscreen (hides system bars)
 * - Swipe left for Brightness, swipe right for Volume, swipe horizontally to Seek
 * - Double-tap left/right for -10s / +10s
 * - Screen Lock, Aspect Ratio modes (Fit/Crop/Stretch/Fill), Speed, Loop, Audio & Subtitle Track Picker
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerOverlay(
    playbackController: MediaPlaybackController,
    state: PlaybackState,
    isInPipMode: Boolean,
    onEnterPipNow: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    var isLandscape by remember { mutableStateOf(true) }
    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var resizeIndex by remember { mutableIntStateOf(0) }
    var hudToast by remember { mutableStateOf<String?>(null) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showSubtitleDialog by remember { mutableStateOf(false) }

    // Gesture HUD state
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var dragMode by remember { mutableStateOf(DragMode.NONE) }
    var gestureHudLabel by remember { mutableStateOf<String?>(null) }
    var gestureHudFraction by remember { mutableFloatStateOf(0f) }
    var seekPreviewMs by remember { mutableLongStateOf(-1L) }

    val resizeModes = remember {
        listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Crop",
            AspectRatioFrameLayout.RESIZE_MODE_FILL to "Stretch",
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH to "Fill Width"
        )
    }

    // Auto-landscape + Immersive Fullscreen lifecycle
    DisposableEffect(activity) {
        val window = activity?.window
        val prevOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity?.requestedOrientation = prevOrientation
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    LaunchedEffect(isLandscape) {
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    LaunchedEffect(controlsVisible, state.isPlaying, isLocked) {
        if (controlsVisible && state.isPlaying) {
            delay(3500L)
            controlsVisible = false
        }
    }

    LaunchedEffect(hudToast) {
        if (hudToast != null) {
            delay(1300L)
            hudToast = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
            .pointerInput(isLocked, containerSize) {
                detectTapGestures(
                    onTap = {
                        controlsVisible = !controlsVisible
                    },
                    onDoubleTap = { offset ->
                        if (isLocked) return@detectTapGestures
                        val half = containerSize.width / 2f
                        if (offset.x < half) {
                            playbackController.skipBackward(10_000L)
                            hudToast = "−10s"
                        } else {
                            playbackController.skipForward(10_000L)
                            hudToast = "+10s"
                        }
                    }
                )
            }
            .pointerInput(isLocked, containerSize, state.durationMs) {
                var startBrightness = 0.5f
                var startVolume = 0.5f
                var startSeekMs = 0L
                var accumX = 0f
                var accumY = 0f

                detectDragGestures(
                    onDragStart = { startOffset ->
                        if (isLocked) return@detectDragGestures
                        dragMode = DragMode.NONE
                        accumX = 0f
                        accumY = 0f

                        val currentBright = activity?.window?.attributes?.screenBrightness ?: -1f
                        startBrightness = if (currentBright in 0f..1f) currentBright else 0.5f
                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        startVolume = curVol.toFloat() / maxVol.toFloat()
                        startSeekMs = playbackController.exoPlayer.currentPosition.coerceAtLeast(0L)
                    },
                    onDrag = { change, dragAmount ->
                        if (isLocked) return@detectDragGestures
                        accumX += dragAmount.x
                        accumY += dragAmount.y

                        if (dragMode == DragMode.NONE && (abs(accumX) > 20f || abs(accumY) > 20f)) {
                            dragMode = if (abs(accumX) > abs(accumY)) {
                                DragMode.SEEK
                            } else if (change.position.x < containerSize.width / 2f) {
                                DragMode.BRIGHTNESS
                            } else {
                                DragMode.VOLUME
                            }
                        }

                        when (dragMode) {
                            DragMode.BRIGHTNESS -> {
                                val delta = -accumY / (containerSize.height.coerceAtLeast(1) * 0.75f)
                                val next = (startBrightness + delta).coerceIn(0.02f, 1.0f)
                                activity?.window?.let { win ->
                                    val lp = win.attributes
                                    lp.screenBrightness = next
                                    win.attributes = lp
                                }
                                gestureHudFraction = next
                                gestureHudLabel = "Brightness ${(next * 100).roundToInt()}%"
                            }
                            DragMode.VOLUME -> {
                                val delta = -accumY / (containerSize.height.coerceAtLeast(1) * 0.75f)
                                val next = (startVolume + delta).coerceIn(0f, 1f)
                                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                audioManager.setStreamVolume(
                                    AudioManager.STREAM_MUSIC,
                                    (next * maxVol).roundToInt(),
                                    0
                                )
                                gestureHudFraction = next
                                gestureHudLabel = "Volume ${(next * 100).roundToInt()}%"
                            }
                            DragMode.SEEK -> {
                                val dur = state.durationMs.coerceAtLeast(1L)
                                val deltaMs = ((accumX / containerSize.width.coerceAtLeast(1)) * 90_000f).toLong()
                                val target = (startSeekMs + deltaMs).coerceIn(0L, dur)
                                seekPreviewMs = target
                                val sign = if (deltaMs >= 0) "+" else "−"
                                gestureHudFraction = target.toFloat() / dur.toFloat()
                                gestureHudLabel = "${MediaPlaybackController.formatTimeMs(target)} ($sign${abs(deltaMs / 1000)}s)"
                            }
                            DragMode.NONE -> Unit
                        }
                    },
                    onDragEnd = {
                        if (dragMode == DragMode.SEEK && seekPreviewMs >= 0L) {
                            playbackController.seekTo(seekPreviewMs)
                        }
                        dragMode = DragMode.NONE
                        gestureHudLabel = null
                        seekPreviewMs = -1L
                    },
                    onDragCancel = {
                        dragMode = DragMode.NONE
                        gestureHudLabel = null
                        seekPreviewMs = -1L
                    }
                )
            }
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = playbackController.exoPlayer
                    useController = false
                    resizeMode = resizeModes[resizeIndex].first
                    keepScreenOn = true
                }
            },
            update = { view ->
                view.player = playbackController.exoPlayer
                view.resizeMode = resizeModes[resizeIndex].first
            },
            modifier = Modifier.fillMaxSize()
        )

        if (state.isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 3.dp,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Gesture HUD Pill (Brightness / Volume / Seek)
        val activeHud = gestureHudLabel
        if (activeHud != null) {
            GlassHudPill(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = 110.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (dragMode == DragMode.BRIGHTNESS || dragMode == DragMode.VOLUME) {
                        Icon(
                            imageVector = if (dragMode == DragMode.BRIGHTNESS) Icons.Rounded.Brightness6 else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = activeHud,
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        LinearProgressIndicator(
                            progress = { gestureHudFraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .width(120.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(50)),
                            color = Color.White,
                            trackColor = Color.White.copy(alpha = 0.25f)
                        )
                    }
                }
            }
        }

        // Quick Toast Pill (-10s, +10s, Aspect Ratio, Speed)
        if (hudToast != null && activeHud == null) {
            GlassHudPill(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 72.dp)
            ) {
                Text(
                    text = hudToast.orEmpty(),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }
        }

        // Locked Mode Minimal Unlock Pill
        AnimatedVisibility(
            visible = isLocked && controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 24.dp)
        ) {
            GlassCircleAction(size = 48, onClick = {
                isLocked = false
                hudToast = "Unlocked"
            }) {
                Icon(Icons.Rounded.Lock, contentDescription = "Unlock screen", tint = Color.White)
            }
        }

        // Full Controls Overlay (hidden during PiP mode or when screen-locked)
        AnimatedVisibility(
            visible = !isInPipMode && !isLocked && controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.72f),
                                Color.Black.copy(alpha = 0.14f),
                                Color.Black.copy(alpha = 0.80f)
                            )
                        )
                    )
            ) {
                // Top Liquid Glass Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                        .align(Alignment.TopCenter),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassCircleAction(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(20.dp))
                    }

                    Text(
                        text = state.currentItem?.fileName ?: "Video",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    // PiP Toggle & Launch Pill
                    Surface(
                        onClick = onEnterPipNow,
                        color = if (state.pipEnabled) Color(0xFF0A84FF) else Color.White.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = "PiP",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }

                    // Audio Track Picker
                    GlassCircleAction(onClick = { showAudioDialog = true }) {
                        Icon(Icons.Rounded.Audiotrack, contentDescription = "Audio track", tint = Color.White, modifier = Modifier.size(19.dp))
                    }

                    // Subtitle Track Picker
                    GlassCircleAction(onClick = { showSubtitleDialog = true }) {
                        Icon(Icons.Rounded.Subtitles, contentDescription = "Subtitles", tint = Color.White, modifier = Modifier.size(19.dp))
                    }

                    // Speed Pill
                    Surface(
                        onClick = {
                            playbackController.cyclePlaybackSpeed()
                            val spd = playbackController.state.value.playbackSpeed
                            hudToast = "Speed ${spd}x"
                        },
                        color = Color.White.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(50)
                    ) {
                        val speedLabel = if (state.playbackSpeed == 1.0f) "1x" else "${state.playbackSpeed}x"
                        Text(
                            text = speedLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }

                    // Rotate Orientation Toggle
                    GlassCircleAction(onClick = {
                        isLandscape = !isLandscape
                        hudToast = if (isLandscape) "Landscape" else "Portrait"
                    }) {
                        Icon(Icons.Rounded.ScreenRotation, contentDescription = "Rotate screen", tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                }

                // Center Transport Controls
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassCircleAction(size = 54, onClick = {
                        playbackController.skipBackward(10_000L)
                        hudToast = "−10s"
                    }) {
                        Icon(Icons.Rounded.Replay10, contentDescription = "Rewind 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                    }

                    GlassCircleAction(size = 72, onClick = playbackController::togglePlayPause) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }

                    GlassCircleAction(size = 54, onClick = {
                        playbackController.skipForward(10_000L)
                        hudToast = "+10s"
                    }) {
                        Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }

                // Bottom Bar: Scrubber + Lock + Loop + Playlist + Aspect Ratio
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 14.dp)
                        .align(Alignment.BottomCenter)
                ) {
                    val duration = state.durationMs.coerceAtLeast(1L)
                    val displayPos = if (seekPreviewMs >= 0L) seekPreviewMs else state.positionMs

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = MediaPlaybackController.formatTimeMs(displayPos),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                        Slider(
                            value = displayPos.toFloat().coerceIn(0f, duration.toFloat()),
                            onValueChange = { playbackController.seekTo(it.toLong()) },
                            valueRange = 0f..duration.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color.White,
                                inactiveTrackColor = Color.White.copy(alpha = 0.30f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp)
                        )
                        val remaining = (state.durationMs - displayPos).coerceAtLeast(0L)
                        Text(
                            text = "-${MediaPlaybackController.formatTimeMs(remaining)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassCircleAction(size = 38, onClick = {
                                isLocked = true
                                controlsVisible = false
                            }) {
                                Icon(Icons.Rounded.LockOpen, contentDescription = "Lock screen", tint = Color.White, modifier = Modifier.size(18.dp))
                            }

                            GlassCircleAction(size = 38, onClick = {
                                playbackController.cycleRepeatMode()
                                hudToast = "Repeat: ${playbackController.state.value.repeatMode.name}"
                            }) {
                                Icon(
                                    imageVector = if (state.repeatMode == PlaybackRepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                    contentDescription = "Repeat mode",
                                    tint = if (state.repeatMode != PlaybackRepeatMode.OFF) Color(0xFF0A84FF) else Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            Surface(
                                onClick = {
                                    playbackController.togglePipEnabled()
                                    val enabled = playbackController.state.value.pipEnabled
                                    hudToast = if (enabled) "Auto-PiP on Home: ON" else "Auto-PiP on Home: OFF (Video stops on Home)"
                                },
                                color = if (state.pipEnabled) Color(0xFF0A84FF) else Color.White.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(50)
                            ) {
                                Text(
                                    text = if (state.pipEnabled) "Auto-PiP On" else "Auto-PiP Off",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }

                        if (state.queue.size > 1) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = playbackController::previous) {
                                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color.White)
                                }
                                Text(
                                    text = "${state.currentIndex + 1} / ${state.queue.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.85f)
                                )
                                IconButton(onClick = playbackController::next) {
                                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color.White)
                                }
                            }
                        }

                        // Aspect Ratio Pill
                        Surface(
                            onClick = {
                                resizeIndex = (resizeIndex + 1) % resizeModes.size
                                hudToast = "Aspect: ${resizeModes[resizeIndex].second}"
                            },
                            color = Color.White.copy(alpha = 0.18f),
                            shape = RoundedCornerShape(50)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(Icons.Rounded.AspectRatio, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Text(
                                    text = resizeModes[resizeIndex].second,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAudioDialog) {
        val tracks = remember(state.currentItem) { playbackController.getTracks(C.TRACK_TYPE_AUDIO) }
        TrackPickerDialog(
            title = "Audio Track",
            tracks = tracks,
            allowDisable = false,
            onSelect = { opt ->
                playbackController.selectTrack(C.TRACK_TYPE_AUDIO, opt.groupIndex, opt.trackIndex)
                showAudioDialog = false
            },
            onDisable = { showAudioDialog = false },
            onDismiss = { showAudioDialog = false }
        )
    }

    if (showSubtitleDialog) {
        val tracks = remember(state.currentItem) { playbackController.getTracks(C.TRACK_TYPE_TEXT) }
        TrackPickerDialog(
            title = "Subtitles",
            tracks = tracks,
            allowDisable = true,
            onSelect = { opt ->
                playbackController.selectTrack(C.TRACK_TYPE_TEXT, opt.groupIndex, opt.trackIndex)
                showSubtitleDialog = false
            },
            onDisable = {
                playbackController.disableTrackType(C.TRACK_TYPE_TEXT)
                showSubtitleDialog = false
            },
            onDismiss = { showSubtitleDialog = false }
        )
    }
}

@Composable
private fun TrackPickerDialog(
    title: String,
    tracks: List<MediaPlaybackController.TrackOption>,
    allowDisable: Boolean,
    onSelect: (MediaPlaybackController.TrackOption) -> Unit,
    onDisable: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (allowDisable) {
                    TextButton(onClick = onDisable, modifier = Modifier.fillMaxWidth()) {
                        Text("Off / Disabled")
                    }
                }
                if (tracks.isEmpty()) {
                    Text(
                        text = "No embedded tracks found in this video.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    tracks.forEach { track ->
                        TextButton(
                            onClick = { onSelect(track) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (track.isSelected) "✓ ${track.label}" else track.label,
                                fontWeight = if (track.isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun GlassCircleAction(
    size: Int = 40,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.18f))
            .border(
                width = 0.75.dp,
                brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.08f))),
                shape = CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun GlassHudPill(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.65f))
            .border(
                width = 0.75.dp,
                brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.40f), Color.White.copy(alpha = 0.08f))),
                shape = RoundedCornerShape(20.dp)
            )
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        content()
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

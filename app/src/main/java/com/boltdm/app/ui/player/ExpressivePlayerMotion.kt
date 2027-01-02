package com.boltdm.app.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.boltdm.app.player.PlaybackRepeatMode
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Spring-animated glyph crossfade & scale pop (0.6x -> 1.0x).
 */
@Composable
fun <T> GlyphSwap(
    targetState: T,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit
) {
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(animationSpec = tween(150)) +
                scaleIn(
                    initialScale = 0.6f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )) togetherWith (fadeOut(animationSpec = tween(120)) +
                scaleOut(targetScale = 0.6f, animationSpec = tween(120)))
        },
        contentAlignment = Alignment.Center,
        label = "glyph_swap"
    ) { state ->
        content(state)
    }
}

/**
 * Rotates its child a full 360° with spring overshoot whenever [active] flips from false to true.
 */
@Composable
fun TurnOnChange(
    active: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    var previous by remember { mutableStateOf(active) }
    val rotation = remember { Animatable(0f) }

    LaunchedEffect(active) {
        if (!previous && active) {
            rotation.snapTo(0f)
            rotation.animateTo(
                targetValue = 360f,
                animationSpec = spring(
                    dampingRatio = 0.66f,
                    stiffness = 380f
                )
            )
            rotation.snapTo(0f)
        }
        previous = active
    }

    Box(
        modifier = modifier.graphicsLayer { rotationZ = rotation.value },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Remembers a visual pressed state with a minimum 40ms hold so quick taps still
 * visibly trigger the press-squish spring.
 */
@Composable
private fun rememberHeldPressState(interactionSource: MutableInteractionSource): Boolean {
    val rawPressed by interactionSource.collectIsPressedAsState()
    var visualPressed by remember { mutableStateOf(false) }

    LaunchedEffect(rawPressed) {
        if (rawPressed) {
            visualPressed = true
        } else if (visualPressed) {
            delay(40L)
            visualPressed = false
        }
    }
    return visualPressed
}

/**
 * Expressive 3-button transport bar:
 * - Full-width proportional layout (68 : 104 : 68) at 72.dp height
 * - Press-squish physics: pressing any button widens it by +15% on a spring while
 *   immediate neighbours yield symmetrically so total row width never shifts
 * - Play/Pause shape morphs smoothly between full pill (paused) and soft squircle (playing)
 * - GlyphSwap crossfades & pops the Play/Pause icon
 */
@Composable
fun ExpressivePlaybackTransport(
    isPlaying: Boolean,
    accentColor: Color,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 72.dp
) {
    val haptics = LocalHapticFeedback.current
    val prevSource = remember { MutableInteractionSource() }
    val playSource = remember { MutableInteractionSource() }
    val nextSource = remember { MutableInteractionSource() }

    val prevPressed = rememberHeldPressState(prevSource)
    val playPressed = rememberHeldPressState(playSource)
    val nextPressed = rememberHeldPressState(nextSource)

    val pressedIndex = when {
        playPressed -> 1
        prevPressed -> 0
        nextPressed -> 2
        else -> null
    }

    val squishRatio = 0.15f
    val restPrev = 68f
    val restPlay = 104f
    val restNext = 68f

    // Compute proportional factors where neighbours yield exactly what the pressed button gains
    val targetPrevFactor = when (pressedIndex) {
        0 -> 1f + squishRatio
        1 -> 1f - (restPlay * squishRatio / 2f) / restPrev
        else -> 1f
    }
    val targetPlayFactor = when (pressedIndex) {
        1 -> 1f + squishRatio
        0 -> 1f - (restPrev * squishRatio) / restPlay
        2 -> 1f - (restNext * squishRatio) / restPlay
        else -> 1f
    }
    val targetNextFactor = when (pressedIndex) {
        2 -> 1f + squishRatio
        1 -> 1f - (restPlay * squishRatio / 2f) / restNext
        else -> 1f
    }

    val spatialSpring = spring<Float>(dampingRatio = 0.68f, stiffness = 580f)
    val prevFactor by animateFloatAsState(targetPrevFactor, spatialSpring, label = "prev_squish")
    val playFactor by animateFloatAsState(targetPlayFactor, spatialSpring, label = "play_squish")
    val nextFactor by animateFloatAsState(targetNextFactor, spatialSpring, label = "next_squish")

    val playCorner by animateDpAsState(
        targetValue = if (isPlaying) 22.dp else height / 2,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 460f),
        label = "play_corner"
    )
    val prevCorner by animateDpAsState(
        targetValue = if (prevPressed) 26.dp else 20.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "prev_corner"
    )
    val nextCorner by animateDpAsState(
        targetValue = if (nextPressed) 26.dp else 20.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "next_corner"
    )

    val prevWeight = (restPrev * prevFactor).coerceAtLeast(24f)
    val playWeight = (restPlay * playFactor).coerceAtLeast(36f)
    val nextWeight = (restNext * nextFactor).coerceAtLeast(24f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .weight(prevWeight)
                .fillMaxHeight()
                .clip(RoundedCornerShape(prevCorner))
                .background(Color.White.copy(alpha = 0.16f))
                .clickable(
                    interactionSource = prevSource,
                    indication = null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onPrevious()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = "Previous",
                tint = Color.White,
                modifier = Modifier.size(32.dp)
            )
        }

        Box(
            modifier = Modifier
                .weight(playWeight)
                .fillMaxHeight()
                .clip(RoundedCornerShape(playCorner))
                .background(accentColor)
                .clickable(
                    interactionSource = playSource,
                    indication = null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTogglePlayPause()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            GlyphSwap(targetState = isPlaying) { playing ->
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "Pause" else "Play",
                    tint = Color(0xFF141418),
                    modifier = Modifier.size(38.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(nextWeight)
                .fillMaxHeight()
                .clip(RoundedCornerShape(nextCorner))
                .background(Color.White.copy(alpha = 0.16f))
                .clickable(
                    interactionSource = nextSource,
                    indication = null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNext()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = "Next",
                tint = Color.White,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

/**
 * Compact 2-button expressive transport pair (Play + Next) for MiniPlayerBar
 * with press-squish width trading and Play/Pause shape morphing.
 */
@Composable
fun ExpressiveMiniTransport(
    isPlaying: Boolean,
    showNext: Boolean,
    accentColor: Color,
    surfaceFill: Color,
    contentColor: Color,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val playSource = remember { MutableInteractionSource() }
    val nextSource = remember { MutableInteractionSource() }
    val playPressed = rememberHeldPressState(playSource)
    val nextPressed = rememberHeldPressState(nextSource)

    val squish = 0.14f
    val basePlay = 48f
    val baseNext = 36f
    val targetPlay = when {
        playPressed && showNext -> basePlay * (1f + squish)
        nextPressed && showNext -> basePlay - baseNext * squish
        playPressed -> basePlay * 1.06f
        else -> basePlay
    }
    val targetNext = when {
        nextPressed -> baseNext * (1f + squish)
        playPressed -> baseNext - basePlay * squish
        else -> baseNext
    }

    val spatialSpring = spring<Float>(dampingRatio = 0.68f, stiffness = 580f)
    val playW by animateFloatAsState(targetPlay, spatialSpring, label = "mini_play_w")
    val nextW by animateFloatAsState(targetNext, spatialSpring, label = "mini_next_w")
    val playCorner by animateDpAsState(
        targetValue = if (isPlaying) 12.dp else 19.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 480f),
        label = "mini_play_corner"
    )

    Row(
        modifier = modifier.height(38.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(playW.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(playCorner))
                .background(accentColor)
                .clickable(
                    interactionSource = playSource,
                    indication = null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTogglePlayPause()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            GlyphSwap(targetState = isPlaying) { playing ->
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "Pause" else "Play",
                    tint = Color(0xFF141418),
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        if (showNext) {
            Box(
                modifier = Modifier
                    .width(nextW.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp))
                    .background(surfaceFill)
                    .clickable(
                        interactionSource = nextSource,
                        indication = null,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onNext()
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Next",
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * Connected 2-segment expressive Shuffle + Repeat toolbar:
 * - Round outer pill ends (24.dp), small inner corners (8.dp), hairline 2.dp gap
 * - Pressing one segment widens it by +15% while the sibling yields -15%
 * - Smooth 150ms active fill color transition
 * - TurnOnChange 360° spin on activation + GlyphSwap between Repeat All / Repeat One
 */
@Composable
fun ConnectedModeToolbar(
    shuffleEnabled: Boolean,
    repeatMode: PlaybackRepeatMode,
    accentColor: Color,
    segmentWidth: Dp,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp
) {
    val haptics = LocalHapticFeedback.current
    val shuffleSource = remember { MutableInteractionSource() }
    val repeatSource = remember { MutableInteractionSource() }
    val shufflePressed = rememberHeldPressState(shuffleSource)
    val repeatPressed = rememberHeldPressState(repeatSource)

    val squish = 0.15f
    val shuffleTargetW = when {
        shufflePressed -> segmentWidth.value * (1f + squish)
        repeatPressed -> segmentWidth.value * (1f - squish)
        else -> segmentWidth.value
    }
    val repeatTargetW = when {
        repeatPressed -> segmentWidth.value * (1f + squish)
        shufflePressed -> segmentWidth.value * (1f - squish)
        else -> segmentWidth.value
    }

    val spatialSpring = spring<Float>(dampingRatio = 0.68f, stiffness = 580f)
    val shuffleW by animateFloatAsState(shuffleTargetW, spatialSpring, label = "shuffle_w")
    val repeatW by animateFloatAsState(repeatTargetW, spatialSpring, label = "repeat_w")

    val restFill = Color.White.copy(alpha = 0.16f)
    val activeFill = accentColor.copy(alpha = 0.42f)

    val shuffleBg by animateColorAsState(
        targetValue = if (shuffleEnabled) activeFill else restFill,
        animationSpec = tween(160),
        label = "shuffle_bg"
    )
    val shuffleTint by animateColorAsState(
        targetValue = if (shuffleEnabled) Color.White else Color.White.copy(alpha = 0.82f),
        animationSpec = tween(160),
        label = "shuffle_tint"
    )

    val repeatActive = repeatMode != PlaybackRepeatMode.OFF
    val repeatBg by animateColorAsState(
        targetValue = if (repeatActive) activeFill else restFill,
        animationSpec = tween(160),
        label = "repeat_bg"
    )
    val repeatTint by animateColorAsState(
        targetValue = if (repeatActive) Color.White else Color.White.copy(alpha = 0.82f),
        animationSpec = tween(160),
        label = "repeat_tint"
    )

    val outer = height / 2
    val inner = 8.dp

    Row(
        modifier = modifier.height(height),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(shuffleW.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner))
                .background(shuffleBg)
                .clickable(
                    interactionSource = shuffleSource,
                    indication = null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleShuffle()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            TurnOnChange(active = shuffleEnabled) {
                Icon(
                    imageVector = Icons.Rounded.Shuffle,
                    contentDescription = "Shuffle",
                    tint = shuffleTint,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(2.dp))

        Box(
            modifier = Modifier
                .width(repeatW.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(topStart = inner, bottomStart = inner, topEnd = outer, bottomEnd = outer))
                .background(repeatBg)
                .clickable(
                    interactionSource = repeatSource,
                    indication = null,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onCycleRepeat()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            TurnOnChange(active = repeatActive) {
                GlyphSwap(targetState = repeatMode == PlaybackRepeatMode.ONE) { isOne ->
                    Icon(
                        imageVector = if (isOne) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        contentDescription = "Repeat",
                        tint = repeatTint,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

/**
 * Symmetrical standalone footer pill matching [ConnectedModeToolbar]'s exact segment width and height.
 */
@Composable
fun ExpressiveFooterPill(
    active: Boolean,
    accentColor: Color,
    width: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
    content: @Composable () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val source = remember { MutableInteractionSource() }
    val pressed = rememberHeldPressState(source)

    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 600f),
        label = "footer_pill_scale"
    )
    val bg by animateColorAsState(
        targetValue = if (active) accentColor.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.16f),
        animationSpec = tween(160),
        label = "footer_pill_bg"
    )
    val corner by animateDpAsState(
        targetValue = if (active) 16.dp else height / 2,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 480f),
        label = "footer_pill_corner"
    )

    Box(
        modifier = modifier
            .width(width)
            .height(height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(corner))
            .background(bg)
            .clickable(
                interactionSource = source,
                indication = null,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Hold-reactive tapered wavy progress scrubber:
 * - Smooth animated sine wave along played segment while playing, tapering down over 9.dp at both ends
 * - Flattens smoothly when paused
 * - While held/scrubbing: track springs thicker (4.dp -> 8.dp) and vertical handle grows (24.dp -> 32.dp)
 * - Reports live preview fraction while dragging and commits seek cleanly on release
 */
@Composable
fun ExpressiveWavyScrubber(
    progress: Float,
    isPlaying: Boolean,
    accentColor: Color,
    onPreviewFraction: (Float?) -> Unit,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var isHeld by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(progress) }

    val phaseState = if (isPlaying && !isHeld) {
        val infinite = rememberInfiniteTransition(label = "wave_phase")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "wave_phase_val"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }
    val swellState = animateFloatAsState(
        targetValue = if (isPlaying && !isHeld) 1f else 0f,
        animationSpec = tween(durationMillis = 250),
        label = "wave_swell"
    )
    val holdSpringState = animateFloatAsState(
        targetValue = if (isHeld) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 520f),
        label = "scrubber_hold"
    )

    val wavePath = remember { Path() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onSeekFraction(frac)
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isHeld = true
                            val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            dragFraction = frac
                            onPreviewFraction(frac)
                        },
                        onHorizontalDrag = { change, _ ->
                            val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            dragFraction = frac
                            onPreviewFraction(frac)
                        },
                        onDragEnd = {
                            val finalFrac = dragFraction
                            isHeld = false
                            onPreviewFraction(null)
                            onSeekFraction(finalFrac)
                        },
                        onDragCancel = {
                            isHeld = false
                            onPreviewFraction(null)
                        }
                    )
                }
        ) {
            val w = size.width
            val midY = size.height / 2f
            val holdSpring = holdSpringState.value
            val swell = swellState.value
            val displayedProgress = if (isHeld) dragFraction else progress.coerceIn(0f, 1f)
            val strokePx = (4f + 4f * holdSpring).dp.toPx()
            val handleHalfH = (12f + 4f * holdSpring).dp.toPx() // 24.dp -> 32.dp total
            val handleWidth = 4.dp.toPx()
            val pad = handleWidth / 2f
            val usableW = (w - pad * 2f).coerceAtLeast(1f)
            val thumbX = pad + displayedProgress * usableW
            val gap = 7.dp.toPx()

            // Inactive remaining track with clean gap after thumb
            val inactiveStart = thumbX + gap
            if (inactiveStart < w - pad) {
                drawLine(
                    color = Color.White.copy(alpha = 0.24f),
                    start = Offset(inactiveStart, midY),
                    end = Offset(w - pad, midY),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round
                )
            }

            // Active played track: zero-allocation Path.rewind() + unit-vector rotation recurrence
            // (1 sin/cos per frame instead of ~400 sin() evaluations per frame)
            val activeEnd = (thumbX - gap).coerceAtLeast(pad)
            if (activeEnd > pad + 1f) {
                val ampPx = (3.6f * swell).dp.toPx()
                if (ampPx < 0.25f) {
                    drawLine(
                        color = accentColor,
                        start = Offset(pad, midY),
                        end = Offset(activeEnd, midY),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round
                    )
                } else {
                    val phase = phaseState.value
                    val wavelength = 22.dp.toPx()
                    val taperPx = 9.dp.toPx()
                    val span = activeEnd - pad
                    val steps = (span / 3f).toInt().coerceAtLeast(4)
                    val dx = span / steps
                    val angleStep = (dx / wavelength) * (2.0 * PI)
                    val sinStep = sin(angleStep).toFloat()
                    val cosStep = kotlin.math.cos(angleStep).toFloat()
                    var s = sin(-phase.toDouble()).toFloat()
                    var c = kotlin.math.cos(-phase.toDouble()).toFloat()

                    wavePath.rewind()
                    for (i in 0..steps) {
                        val x = pad + i * dx
                        val distStart = x - pad
                        val distEnd = activeEnd - x
                        val taper = min(1f, min(distStart, distEnd) / taperPx).coerceIn(0f, 1f)
                        val y = midY + s * ampPx * taper
                        if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                        val nextS = s * cosStep + c * sinStep
                        c = c * cosStep - s * sinStep
                        s = nextS
                    }
                    drawPath(
                        path = wavePath,
                        color = accentColor,
                        style = Stroke(
                            width = strokePx,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }
            }

            // Vertical pill handle thumb that grows smoothly while held
            drawLine(
                color = Color.White,
                start = Offset(thumbX, midY - handleHalfH),
                end = Offset(thumbX, midY + handleHalfH),
                strokeWidth = handleWidth,
                cap = StrokeCap.Round
            )
        }
    }
}

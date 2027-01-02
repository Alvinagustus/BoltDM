package com.boltdm.app.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boltdm.app.player.PlaybackState
import com.boltdm.app.ui.components.AnimatedEqualizerBars
import com.boltdm.app.ui.components.LiquidGlassSurface
import com.boltdm.app.ui.theme.AppleMusicPink
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating Liquid Glass Mini-Player bar showing embedded album art with smooth crossfade,
 * expressive Play+Next press-squish transport, horizontal swipe-to-dismiss, and close button.
 */
@Composable
fun MiniPlayerBar(
    state: PlaybackState,
    positionMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val item = state.currentItem ?: return
    val meta = state.currentMetadata
    val targetAccent = when {
        state.isVideo -> Color(0xFF0A84FF)
        meta != null -> Color(meta.dominantColorArgb)
        else -> AppleMusicPink
    }
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(350),
        label = "mini_accent"
    )
    val softAccent by animateColorAsState(
        targetValue = lerp(targetAccent, Color.White, 0.45f),
        animationSpec = tween(350),
        label = "mini_soft_accent"
    )

    val scope = rememberCoroutineScope()
    val offsetX = remember(item.id) { Animatable(0f) }
    val dragAlpha = (1f - (abs(offsetX.value) / 500f)).coerceIn(0.25f, 1f)

    LiquidGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
            .alpha(dragAlpha)
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { delta ->
                    scope.launch { offsetX.snapTo(offsetX.value + delta) }
                },
                onDragStopped = {
                    if (abs(offsetX.value) > 180f) {
                        onDismiss()
                    } else {
                        scope.launch { offsetX.animateTo(0f, spring()) }
                    }
                }
            ),
        shape = RoundedCornerShape(18.dp),
        elevation = 14.dp,
        onClick = onExpand
    ) {
        Column {
            val posMs by positionMsFlow.collectAsStateWithLifecycle()
            val progressFrac = if (state.durationMs > 0L) {
                (posMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            LinearProgressIndicator(
                progress = { progressFrac },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = accent,
                trackColor = Color.Transparent
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            Brush.linearGradient(listOf(accent, Color(0xFF2C2C34)))
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = item.id to meta?.artwork,
                        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                        label = "mini_art_crossfade"
                    ) { (_, art) ->
                        if (art != null && !state.isVideo) {
                            Image(
                                bitmap = art.asImageBitmap(),
                                contentDescription = meta?.title ?: item.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (!state.isVideo && state.isPlaying) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                AnimatedEqualizerBars(color = Color.White, isPlaying = true)
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (state.isVideo) Icons.Rounded.VideoLibrary else Icons.Rounded.MusicNote,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = meta?.title ?: item.fileName.substringBeforeLast('.').ifBlank { item.fileName },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = meta?.let { "${it.artist} · ${it.codec}" }
                            ?: if (state.isPlaying) "Now Playing" else "Paused",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                ExpressiveMiniTransport(
                    isPlaying = state.isPlaying,
                    showNext = state.queue.size > 1,
                    accentColor = softAccent,
                    surfaceFill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext
                )

                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close player",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

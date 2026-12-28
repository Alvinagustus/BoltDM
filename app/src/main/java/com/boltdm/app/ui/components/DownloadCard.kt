package com.boltdm.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.boltdm.app.data.db.DownloadWithSegments
import com.boltdm.app.data.db.SegmentEntity
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadStatus
import com.boltdm.app.data.model.SegmentStatus
import com.boltdm.app.engine.UrlClassifier
import com.boltdm.app.player.MediaPlaybackController

/**
 * Inset Grouped Download Row with Circular Progress Ring,
 * compact cancel button, and expandable multi-thread segment / error details.
 */
@Composable
fun DownloadRow(
    item: DownloadWithSegments,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onPrimaryTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val download = item.download
    var expanded by remember(download.id) { mutableStateOf(false) }

    val isPlayableCompleted = download.status == DownloadStatus.COMPLETED &&
        MediaPlaybackController.isPlayableMedia(download)

    val statusColor = when (download.status) {
        DownloadStatus.DOWNLOADING, DownloadStatus.PROBING, DownloadStatus.MERGING -> MaterialTheme.colorScheme.primary
        DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.secondary
        DownloadStatus.PAUSED, DownloadStatus.QUEUED -> MaterialTheme.colorScheme.tertiary
        DownloadStatus.FAILED, DownloadStatus.CANCELED -> MaterialTheme.colorScheme.error
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .bounceCombinedClick(
                pressedScale = 0.985f,
                onClick = {
                    when {
                        isPlayableCompleted || download.status == DownloadStatus.COMPLETED -> onPrimaryTap()
                        item.segments.size > 1 || !download.errorMessage.isNullOrBlank() -> expanded = !expanded
                    }
                },
                onLongClick = onLongPress
            )
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            // Media Thumb (64x42 for video, 48x48 for audio/files)
            val isVid = download.category == DownloadCategory.VIDEO
            Box(
                modifier = Modifier
                    .size(width = if (isVid) 60.dp else 46.dp, height = if (isVid) 42.dp else 46.dp)
                    .clip(RoundedCornerShape(if (isVid) 8.dp else 10.dp))
                    .background(statusColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = categoryIcon(download.category),
                    contentDescription = download.category.displayName,
                    tint = statusColor,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = download.fileName.substringBeforeLast('.').ifBlank { download.fileName },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val subtitle = when (download.status) {
                    DownloadStatus.DOWNLOADING -> {
                        val parts = mutableListOf<String>()
                        if (download.speedBytesPerSec > 0L) {
                            parts += UrlClassifier.formatSpeed(download.speedBytesPerSec)
                        }
                        parts += "${download.progressPercent.toInt()}%"
                        if (download.supportsRange && download.threadCount > 1) {
                            parts += "${download.threadCount}T"
                        }
                        parts.joinToString(" · ")
                    }
                    DownloadStatus.PROBING, DownloadStatus.MERGING -> download.statusDetail ?: "Preparing…"
                    DownloadStatus.QUEUED -> "Queued"
                    DownloadStatus.PAUSED -> "Paused · ${download.progressPercent.toInt()}%"
                    DownloadStatus.COMPLETED -> {
                        val ext = download.fileName.substringAfterLast('.', "").uppercase()
                        val size = UrlClassifier.formatBytes(download.totalBytes)
                        if (ext.isNotEmpty()) "$ext · $size" else size
                    }
                    DownloadStatus.FAILED -> download.errorMessage ?: "Failed · Tap for details"
                    DownloadStatus.CANCELED -> "Canceled"
                }

                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (download.status == DownloadStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Right Controls: Circular Progress Ring + Mini Cancel, or Play Pill
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    download.status.canPause -> {
                        CircularProgressRingButton(
                            progress = (download.progressPercent / 100f).coerceIn(0.04f, 1f),
                            icon = Icons.Rounded.Pause,
                            contentDescription = "Pause",
                            color = MaterialTheme.colorScheme.primary,
                            onClick = onPause
                        )
                    }
                    download.status.canResume -> {
                        CircularProgressRingButton(
                            progress = (download.progressPercent / 100f).coerceIn(0f, 1f),
                            icon = if (download.status == DownloadStatus.FAILED) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow,
                            contentDescription = "Resume",
                            color = if (download.status == DownloadStatus.FAILED) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            },
                            onClick = onResume
                        )
                    }
                    isPlayableCompleted -> {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .bounceClick(0.90f, onPrimaryTap)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    download.status == DownloadStatus.COMPLETED -> {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .bounceClick(0.90f, onPrimaryTap)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "Open",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Compact circular cancel / remove button (.cancel-mini-btn)
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .bounceClick(0.88f, onDelete)
                        .clip(CircleShape)
                        .background(Color(0x1F787880)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Remove",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        // Expandable parallel thread bars
        AnimatedVisibility(visible = expanded && item.segments.size > 1) {
            SegmentBarsGrid(
                segments = item.segments,
                modifier = Modifier.padding(top = 10.dp)
            )
        }

        // Expandable full error detail
        AnimatedVisibility(visible = expanded && !download.errorMessage.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.10f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            ) {
                Text(
                    text = download.errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
    }
}

@Composable
private fun SegmentBarsGrid(
    segments: List<SegmentEntity>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = "Parallel Threads (${segments.size})",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary
        )
        segments.sortedBy { it.segmentIndex }.forEach { seg ->
            val segColor = when (seg.status) {
                SegmentStatus.COMPLETED -> MaterialTheme.colorScheme.secondary
                SegmentStatus.DOWNLOADING -> MaterialTheme.colorScheme.primary
                SegmentStatus.PAUSED -> MaterialTheme.colorScheme.tertiary
                SegmentStatus.FAILED -> MaterialTheme.colorScheme.error
                SegmentStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "T${seg.segmentIndex + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(24.dp)
                )
                LinearProgressIndicator(
                    progress = { seg.progressFraction },
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(50)),
                    color = segColor,
                    trackColor = MaterialTheme.colorScheme.surface
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${(seg.progressFraction * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = segColor,
                    modifier = Modifier.width(34.dp)
                )
            }
        }
    }
}

private fun categoryIcon(category: DownloadCategory): ImageVector = when (category) {
    DownloadCategory.VIDEO -> Icons.Rounded.VideoFile
    DownloadCategory.AUDIO -> Icons.Rounded.AudioFile
    DownloadCategory.DOCUMENT -> Icons.Rounded.Description
    DownloadCategory.COMPRESSED -> Icons.Rounded.FolderZip
    DownloadCategory.PROGRAM -> Icons.Rounded.Android
    DownloadCategory.OTHER -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

package com.boltdm.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.boltdm.app.data.LocalMediaFolder
import com.boltdm.app.data.LocalMediaRepository
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.UserSettings
import com.boltdm.app.engine.UrlClassifier
import com.boltdm.app.ui.theme.AppleIndigo
import com.boltdm.app.ui.theme.AppleMusicPink
import kotlin.math.roundToInt

/**
 * Unified Offline Library tab:
 * - Apple Search Field
 * - Apple 3-Segment Control (All | Video | Music)
 * - SAF Device Folder Picker & Filter chips
 * - Inset Grouped media rows with real video thumbnails and live equalizer bars
 */
@Composable
fun LibraryTabContent(
    videos: List<DownloadEntity>,
    tracks: List<DownloadEntity>,
    pickedFolders: List<LocalMediaFolder>,
    selectedFolder: String?,
    isScanning: Boolean,
    currentlyPlayingId: Long?,
    isPlayingNow: Boolean,
    localMediaRepository: LocalMediaRepository,
    audioMetadataExtractor: com.boltdm.app.player.AudioMetadataExtractor,
    onSelectFolder: (String?) -> Unit,
    onPickFolder: () -> Unit,
    onPlayItem: (DownloadEntity, List<DownloadEntity>) -> Unit,
    onLongPressItem: (DownloadEntity) -> Unit,
    bottomPadding: Int
) {
    var searchQuery by remember { mutableStateOf("") }
    var segmentIndex by remember { mutableIntStateOf(0) } // 0 = All, 1 = Video, 2 = Music

    val combined = remember(videos, tracks, segmentIndex, searchQuery) {
        val base = when (segmentIndex) {
            1 -> videos
            2 -> tracks
            else -> (videos + tracks).sortedByDescending { it.completedAt ?: it.createdAt }
        }
        if (searchQuery.isBlank()) base else base.filter {
            it.fileName.contains(searchQuery, ignoreCase = true) ||
                it.savePath.contains(searchQuery, ignoreCase = true)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 4.dp,
            bottom = bottomPadding.dp
        )
    ) {
        // Apple Search Field (.search-field)
        item(key = "search_bar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x1F767680))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "Search tracks or videos",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(20.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Apple 3-Segment Control (.app-seg)
        item(key = "media_segments") {
            Box(modifier = Modifier.padding(bottom = 12.dp)) {
                AppleSegmentedControl(
                    options = listOf("All", "Video", "Music"),
                    selectedIndex = segmentIndex,
                    onSelect = { segmentIndex = it }
                )
            }
        }

        // Device Folder Picker & Filter Row
        item(key = "folder_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .bounceClick(0.94f, onPickFolder)
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CreateNewFolder,
                            contentDescription = "Pick folder",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Pick Folder",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                FilterChip(
                    selected = selectedFolder == null,
                    onClick = { onSelectFolder(null) },
                    label = { Text("All Folders") }
                )

                FilterChip(
                    selected = selectedFolder == com.boltdm.app.ui.DownloadViewModel.FOLDER_FILTER_DOWNLOADED,
                    onClick = { onSelectFolder(com.boltdm.app.ui.DownloadViewModel.FOLDER_FILTER_DOWNLOADED) },
                    label = { Text("Downloaded") }
                )

                pickedFolders.forEach { folder ->
                    FilterChip(
                        selected = selectedFolder == folder.treeUri,
                        onClick = { onSelectFolder(folder.treeUri) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(14.dp))
                        },
                        label = { Text("${folder.displayName} (${folder.videoCount + folder.audioCount})") }
                    )
                }

                if (isScanning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                }
            }
        }

        // Virtualized Inset Grouped Media List (only composes visible rows on screen)
        if (combined.isEmpty()) {
            item(key = "empty_state") {
                AppleEmptyState(
                    icon = if (segmentIndex == 2) Icons.Rounded.MusicNote else Icons.Rounded.VideoLibrary,
                    accent = MaterialTheme.colorScheme.primary,
                    title = "Your Library is Empty",
                    subtitle = "Download videos or songs from Grab, or tap Pick Folder to browse media already on your phone.",
                    actionLabel = "Pick Device Folder",
                    onAction = onPickFolder
                )
            }
        } else {
            itemsIndexed(
                items = combined,
                key = { _, item -> item.id }
            ) { index, item ->
                val isVideo = item.category == DownloadCategory.VIDEO
                val isCurrent = item.id == currentlyPlayingId
                val topRadius = if (index == 0) 14.dp else 0.dp
                val bottomRadius = if (index == combined.lastIndex) 14.dp else 0.dp
                val shape = RoundedCornerShape(
                    topStart = topRadius,
                    topEnd = topRadius,
                    bottomStart = bottomRadius,
                    bottomEnd = bottomRadius
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            top = if (index == 0) 0.dp else 0.dp,
                            bottom = if (index == combined.lastIndex) 4.dp else 0.dp
                        )
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    LibraryMediaRow(
                        item = item,
                        isVideo = isVideo,
                        isCurrent = isCurrent,
                        isPlayingNow = isPlayingNow,
                        localMediaRepository = localMediaRepository,
                        audioMetadataExtractor = audioMetadataExtractor,
                        onClick = {
                            val playlist = if (isVideo) videos else tracks
                            onPlayItem(item, playlist.ifEmpty { listOf(item) })
                        },
                        onLongClick = { onLongPressItem(item) }
                    )
                    if (index < combined.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = if (isVideo) 88.dp else 72.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryMediaRow(
    item: DownloadEntity,
    isVideo: Boolean,
    isCurrent: Boolean,
    isPlayingNow: Boolean,
    localMediaRepository: LocalMediaRepository,
    audioMetadataExtractor: com.boltdm.app.player.AudioMetadataExtractor,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    var thumbnail by remember(item.id) {
        mutableStateOf(if (isVideo) localMediaRepository.getCachedThumbnail(item) else null)
    }
    var audioMeta by remember(item.id) {
        mutableStateOf(if (!isVideo) audioMetadataExtractor.getCached(item) else null)
    }

    if (isVideo) {
        LaunchedEffect(item.id, item.publishedUri, item.savePath) {
            if (thumbnail == null) {
                thumbnail = localMediaRepository.loadVideoThumbnail(item)
            }
        }
    } else {
        LaunchedEffect(item.id, item.publishedUri, item.savePath) {
            if (audioMeta == null) {
                audioMeta = audioMetadataExtractor.extract(item)
            }
        }
    }

    val vidImageBitmap = remember(thumbnail) { thumbnail?.asImageBitmap() }
    val artImageBitmap = remember(audioMeta?.artwork) { audioMeta?.artwork?.asImageBitmap() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .bounceCombinedClick(
                pressedScale = 0.985f,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail (64x42 for video, 48x48 embedded cover art for audio)
        Box(
            modifier = Modifier
                .size(width = if (isVideo) 64.dp else 48.dp, height = if (isVideo) 42.dp else 48.dp)
                .clip(RoundedCornerShape(if (isVideo) 8.dp else 10.dp))
                .background(
                    Brush.linearGradient(
                        if (isVideo) listOf(MaterialTheme.colorScheme.primary, AppleIndigo)
                        else listOf(AppleMusicPink, Color(0xFFBF5AF2))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            when {
                isVideo && vidImageBitmap != null -> {
                    Image(
                        bitmap = vidImageBitmap,
                        contentDescription = item.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                    }
                }
                !isVideo && artImageBitmap != null -> {
                    Image(
                        bitmap = artImageBitmap,
                        contentDescription = audioMeta?.title ?: item.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                else -> {
                    Icon(
                        imageVector = if (isVideo) Icons.Rounded.VideoLibrary else Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = audioMeta?.title ?: item.fileName.substringBeforeLast('.').ifBlank { item.fileName },
                style = MaterialTheme.typography.bodyMedium,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = if (!isVideo && audioMeta != null) {
                val m = audioMeta!!
                val dur = if (m.durationMs > 0L) " · ${com.boltdm.app.player.MediaPlaybackController.formatTimeMs(m.durationMs)}" else ""
                "${m.artist} · ${m.codec}$dur"
            } else {
                val ext = item.fileName.substringAfterLast('.', if (isVideo) "MP4" else "MP3").uppercase()
                val folder = item.statusDetail?.takeIf { it.isNotBlank() && it != "Completed" } ?: "Offline"
                "$ext · ${UrlClassifier.formatBytes(item.totalBytes)} · $folder"
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (isCurrent) {
            Spacer(modifier = Modifier.width(8.dp))
            AnimatedEqualizerBars(
                color = MaterialTheme.colorScheme.primary,
                isPlaying = isPlayingNow
            )
        }
    }
}

/**
 * Settings tab with Storage Usage bar, Device Media Folders, and system switches.
 */
@Composable
fun SettingsTabContent(
    settings: UserSettings,
    pickedFolders: List<LocalMediaFolder>,
    videoBytes: Long,
    audioBytes: Long,
    otherBytes: Long,
    isUpdatingYtDlp: Boolean,
    ytDlpStatus: String?,
    onDefaultThreadsChange: (Int) -> Unit,
    onMaxConcurrentChange: (Int) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onClipboardMonitorChange: (Boolean) -> Unit,
    onPickFolder: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onUpdateYtDlp: () -> Unit,
    bottomPadding: Int
) {
    val libraryUsed = (videoBytes + audioBytes + otherBytes).coerceAtLeast(0L)
    val (deviceFreeBytes, deviceTotalBytes) = remember {
        runCatching {
            val stat = android.os.StatFs(android.os.Environment.getExternalStorageDirectory().path)
            stat.availableBytes to stat.totalBytes
        }.getOrDefault(0L to 0L)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = bottomPadding.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Storage Usage Card with real device free storage
        AppleInsetGroup {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(
                        text = "Storage",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (deviceTotalBytes > 0L) {
                            "${UrlClassifier.formatBytes(deviceFreeBytes)} free of ${UrlClassifier.formatBytes(deviceTotalBytes)}"
                        } else {
                            "${UrlClassifier.formatBytes(libraryUsed)} in library"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                val safeTotal = if (deviceTotalBytes > 0L) deviceTotalBytes.toFloat() else libraryUsed.coerceAtLeast(1L).toFloat()
                val deviceUsedOther = if (deviceTotalBytes > 0L) {
                    (deviceTotalBytes - deviceFreeBytes - libraryUsed).coerceAtLeast(0L)
                } else {
                    0L
                }
                val vidFrac = (videoBytes / safeTotal).coerceIn(0f, 1f)
                val audFrac = (audioBytes / safeTotal).coerceIn(0f, 1f)
                val othFrac = (otherBytes / safeTotal).coerceIn(0f, 1f)
                val sysFrac = (deviceUsedOther / safeTotal).coerceIn(0f, 1f)
                val freeFrac = (1f - (vidFrac + audFrac + othFrac + sysFrac)).coerceAtLeast(0f)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (vidFrac > 0.005f) {
                        Box(modifier = Modifier.weight(vidFrac).fillMaxSize().background(MaterialTheme.colorScheme.primary))
                    }
                    if (audFrac > 0.005f) {
                        Box(modifier = Modifier.weight(audFrac).fillMaxSize().background(MaterialTheme.colorScheme.secondary))
                    }
                    if (othFrac > 0.005f) {
                        Box(modifier = Modifier.weight(othFrac).fillMaxSize().background(MaterialTheme.colorScheme.tertiary))
                    }
                    if (sysFrac > 0.005f) {
                        Box(modifier = Modifier.weight(sysFrac).fillMaxSize().background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)))
                    }
                    if (freeFrac > 0.005f) {
                        Spacer(modifier = Modifier.weight(freeFrac))
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StorageLegendDot(MaterialTheme.colorScheme.primary, "Video ${UrlClassifier.formatBytes(videoBytes)}")
                    StorageLegendDot(MaterialTheme.colorScheme.secondary, "Music ${UrlClassifier.formatBytes(audioBytes)}")
                    StorageLegendDot(MaterialTheme.colorScheme.tertiary, "Files ${UrlClassifier.formatBytes(otherBytes)}")
                }
            }
        }

        // Device Media Folders
        SettingsSection(title = "Device Media Folders") {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Pick folders on your phone to browse and play local videos and music in Library.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                pickedFolders.forEach { folder ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(folder.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${folder.videoCount} videos · ${folder.audioCount} audio",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onRemoveFolder(folder.treeUri) }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Remove folder", modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Button(
                    onClick = onPickFolder,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Pick Device Folder")
                }
            }
        }

        // Download Engine
        SettingsSection(title = "Download Engine") {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Parallel Threads per File", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${settings.defaultThreads}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = settings.defaultThreads.toFloat(),
                    onValueChange = { onDefaultThreadsChange(it.roundToInt()) },
                    valueRange = 1f..16f,
                    steps = 14
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(start = 14.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outline
            )
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Simultaneous Downloads", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${settings.maxConcurrentDownloads}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = settings.maxConcurrentDownloads.toFloat(),
                    onValueChange = { onMaxConcurrentChange(it.roundToInt()) },
                    valueRange = 1f..5f,
                    steps = 3
                )
            }
        }

        // Preferences with Authentic iOS Green Switches
        SettingsSection(title = "Preferences") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Wi-Fi Only", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Pause downloads on cellular data",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AppleSwitch(checked = settings.wifiOnly, onCheckedChange = onWifiOnlyChange)
            }

            HorizontalDivider(
                modifier = Modifier.padding(start = 14.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outline
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Smart Clipboard", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Detect copied video & file URLs",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AppleSwitch(
                    checked = settings.clipboardMonitorEnabled,
                    onCheckedChange = onClipboardMonitorChange
                )
            }
        }

        // Video Extractor
        SettingsSection(title = "Video Extractor (yt-dlp)") {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Auto-updates every 24h for YouTube, ok.ru, TikTok, Instagram, and X.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onUpdateYtDlp,
                    enabled = !isUpdatingYtDlp,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isUpdatingYtDlp) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(if (isUpdatingYtDlp) "Updating yt-dlp…" else "Update yt-dlp Now")
                }
                if (!ytDlpStatus.isNullOrBlank()) {
                    Text(
                        text = ytDlpStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 4.dp)
        )
        AppleInsetGroup { content() }
    }
}

@Composable
fun AppleEmptyState(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(text = title, style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accent)
            ) {
                Text(actionLabel, color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

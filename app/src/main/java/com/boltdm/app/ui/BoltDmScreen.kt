package com.boltdm.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadStatus
import com.boltdm.app.engine.UrlClassifier
import com.boltdm.app.player.MediaPlaybackController
import androidx.compose.material.icons.rounded.Public
import com.boltdm.app.ui.components.AdBlockBrowserTab
import com.boltdm.app.ui.components.AddDownloadSheet
import com.boltdm.app.ui.components.AppleEmptyState
import com.boltdm.app.ui.components.AppleInsetGroup
import com.boltdm.app.ui.components.GlassTabItem
import com.boltdm.app.ui.components.LiquidGlassCircleButton
import com.boltdm.app.ui.components.LiquidGlassFloatingTabBar
import com.boltdm.app.ui.components.SettingsTabContent
import com.boltdm.app.ui.components.DownloadRow
import com.boltdm.app.ui.components.LibraryTabContent
import com.boltdm.app.ui.components.bounceClick
import com.boltdm.app.ui.player.MiniPlayerBar
import com.boltdm.app.ui.player.NowPlayingSheet
import com.boltdm.app.ui.player.VideoPlayerOverlay

private enum class MainTab(val label: String, val largeTitle: String, val icon: ImageVector) {
    GRAB("Grab", "Grab", Icons.Rounded.Download),
    BROWSER("Browser", "Browser", Icons.Rounded.Public),
    LIBRARY("Library", "Library", Icons.Rounded.VideoLibrary),
    SETTINGS("Settings", "Settings", Icons.Rounded.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoltDmScreen(
    viewModel: DownloadViewModel,
    playbackController: MediaPlaybackController,
    isInPipMode: Boolean,
    incomingSharedUrl: String?,
    onConsumedSharedUrl: () -> Unit,
    onPickFolder: () -> Unit,
    onEnterPipNow: () -> Unit,
    onShareFile: (DownloadEntity) -> Unit,
    onOpenExternalFile: (DownloadEntity) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playbackState by playbackController.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var currentTab by remember { mutableStateOf(MainTab.GRAB) }
    var inlineUrlInput by remember { mutableStateOf("") }
    var browserInitialUrl by remember { mutableStateOf<String?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var addSheetInitialUrl by remember { mutableStateOf("") }
    var showMenu by remember { mutableStateOf(false) }
    var showNowPlayingSheet by remember { mutableStateOf(false) }

    // Tap-and-hold file options & Delete confirmation dialog states
    var contextMenuTarget by remember { mutableStateOf<DownloadEntity?>(null) }
    var deleteConfirmTarget by remember { mutableStateOf<DownloadEntity?>(null) }

    LaunchedEffect(incomingSharedUrl) {
        if (!incomingSharedUrl.isNullOrBlank()) {
            addSheetInitialUrl = incomingSharedUrl
            showAddSheet = true
            onConsumedSharedUrl()
        }
    }

    val handleOpenCompleted: (DownloadEntity, List<DownloadEntity>?) -> Unit = { entity, customPlaylist ->
        when {
            MediaPlaybackController.isVideoFile(entity) -> {
                val playlist = customPlaylist ?: state.completedVideos.ifEmpty { listOf(entity) }
                playbackController.playItem(entity, playlist)
            }
            MediaPlaybackController.isPlayableMedia(entity) -> {
                val playlist = customPlaylist ?: state.completedAudio.ifEmpty { listOf(entity) }
                playbackController.playItem(entity, playlist)
                showNowPlayingSheet = true
            }
            else -> onOpenExternalFile(entity)
        }
    }

    val hasMiniPlayer = playbackState.currentItem != null && !playbackState.isVideoFullscreenOpen && !isInPipMode
    val listBottomPadding = if (hasMiniPlayer) 168 else 104

    val primaryColor = MaterialTheme.colorScheme.primary
    val tabItems = remember(primaryColor) {
        MainTab.entries.map { tab -> GlassTabItem(tab.label, tab.icon, primaryColor) }
    }

    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (!isInPipMode) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Large Title Header (hidden on Browser tab to maximize web viewport)
                if (currentTab == MainTab.BROWSER) {
                    Spacer(modifier = Modifier.statusBarsPadding())
                } else Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 18.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    AnimatedContent(
                        targetState = currentTab.largeTitle,
                        transitionSpec = {
                            (fadeIn(tween(200)) + slideInVertically { it / 6 }) togetherWith fadeOut(tween(120))
                        },
                        label = "header_title"
                    ) { title ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (currentTab == MainTab.GRAB) {
                            Box {
                                LiquidGlassCircleButton(
                                    icon = Icons.Rounded.MoreHoriz,
                                    contentDescription = "Queue actions",
                                    onClick = { showMenu = true }
                                )
                                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Pause All") },
                                        onClick = {
                                            showMenu = false
                                            viewModel.pauseAll()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Resume All") },
                                        onClick = {
                                            showMenu = false
                                            viewModel.resumeAll()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Clear Completed List") },
                                        onClick = {
                                            showMenu = false
                                            viewModel.clearCompleted()
                                        }
                                    )
                                }
                            }
                        }

                        if (currentTab == MainTab.LIBRARY) {
                            LiquidGlassCircleButton(
                                icon = Icons.Rounded.CreateNewFolder,
                                contentDescription = "Pick device folder",
                                onClick = onPickFolder
                            )
                        }
                    }
                }

                // Tab Body
                AnimatedContent(
                    targetState = currentTab,
                    transitionSpec = {
                        (fadeIn(tween(220)) + slideInVertically { it / 28 }) togetherWith fadeOut(tween(140))
                    },
                    modifier = Modifier.weight(1f),
                    label = "tab_body"
                ) { tab ->
                    when (tab) {
                        MainTab.GRAB -> {
                            val activeQueue = remember(state.downloads) {
                                state.downloads.filter { it.download.status != DownloadStatus.COMPLETED }
                            }
                            val recentGrabs = remember(state.downloads) {
                                state.downloads.filter { it.download.status == DownloadStatus.COMPLETED }
                            }

                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 2.dp,
                                    bottom = listBottomPadding.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                // Inline URL Bar
                                item {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(MaterialTheme.colorScheme.surface)
                                            .border(
                                                width = 0.8.dp,
                                                color = MaterialTheme.colorScheme.outline,
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(modifier = Modifier.weight(1f)) {
                                            if (inlineUrlInput.isEmpty()) {
                                                Text(
                                                    text = "Paste video or file link…",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            BasicTextField(
                                                value = inlineUrlInput,
                                                onValueChange = { inlineUrlInput = it },
                                                singleLine = true,
                                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                                    color = MaterialTheme.colorScheme.onSurface
                                                ),
                                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.primary)
                                                .bounceClick(0.94f) {
                                                    val extracted = UrlClassifier.extractUrlFromText(inlineUrlInput)
                                                        ?: inlineUrlInput.trim()
                                                    addSheetInitialUrl = extracted
                                                    showAddSheet = true
                                                    inlineUrlInput = ""
                                                }
                                                .padding(horizontal = 14.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = "Fetch",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }

                                // Smart Clipboard Card
                                val clipUrl = state.detectedClipboardUrl
                                if (clipUrl != null) {
                                    item {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(MaterialTheme.colorScheme.primaryContainer)
                                                .bounceClick(0.98f) {
                                                    addSheetInitialUrl = clipUrl
                                                    showAddSheet = true
                                                    viewModel.dismissClipboardBanner()
                                                }
                                                .padding(horizontal = 14.dp, vertical = 11.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Clipboard detected",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                                Text(
                                                    text = clipUrl,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                text = "Grab",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }

                                // Active Queue Section
                                if (activeQueue.isNotEmpty()) {
                                    item {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Active Queue", style = MaterialTheme.typography.titleSmall)
                                            if (state.totalSpeedBytesPerSec > 0L) {
                                                Text(
                                                    text = UrlClassifier.formatSpeed(state.totalSpeedBytesPerSec),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }

                                    item {
                                        AppleInsetGroup {
                                            activeQueue.forEachIndexed { idx, item ->
                                                DownloadRow(
                                                    item = item,
                                                    onPause = { viewModel.pause(item.download.id) },
                                                    onResume = { viewModel.resume(item.download.id) },
                                                    onDelete = { deleteConfirmTarget = item.download },
                                                    onPrimaryTap = { handleOpenCompleted(item.download, null) },
                                                    onLongPress = { contextMenuTarget = item.download }
                                                )
                                                if (idx < activeQueue.lastIndex) {
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(start = 72.dp),
                                                        thickness = 0.5.dp,
                                                        color = MaterialTheme.colorScheme.outline
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Recent Grabs Section
                                if (recentGrabs.isNotEmpty()) {
                                    item {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Recent Grabs", style = MaterialTheme.typography.titleSmall)
                                            TextButton(
                                                onClick = { currentTab = MainTab.LIBRARY },
                                                contentPadding = PaddingValues(0.dp)
                                            ) {
                                                Text("See Library", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }

                                    item {
                                        AppleInsetGroup {
                                            recentGrabs.forEachIndexed { idx, item ->
                                                DownloadRow(
                                                    item = item,
                                                    onPause = { viewModel.pause(item.download.id) },
                                                    onResume = { viewModel.resume(item.download.id) },
                                                    onDelete = { deleteConfirmTarget = item.download },
                                                    onPrimaryTap = { handleOpenCompleted(item.download, null) },
                                                    onLongPress = { contextMenuTarget = item.download }
                                                )
                                                if (idx < recentGrabs.lastIndex) {
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(start = 72.dp),
                                                        thickness = 0.5.dp,
                                                        color = MaterialTheme.colorScheme.outline
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (activeQueue.isEmpty() && recentGrabs.isEmpty()) {
                                    item {
                                        AppleEmptyState(
                                            icon = Icons.Rounded.Download,
                                            accent = MaterialTheme.colorScheme.primary,
                                            title = "Ready to Grab",
                                            subtitle = "Paste any direct file, HLS (.m3u8), YouTube, ok.ru, TikTok, or Instagram link above and tap Fetch."
                                        )
                                    }
                                }
                            }
                        }

                        MainTab.BROWSER -> {
                            AdBlockBrowserTab(
                                initialUrl = browserInitialUrl,
                                onConsumedInitialUrl = { browserInitialUrl = null },
                                onStartDownload = { captured ->
                                    viewModel.addDownload(
                                        url = captured.url,
                                        customFileName = captured.fileName,
                                        referer = captured.referer,
                                        cookie = captured.cookie
                                    )
                                    currentTab = MainTab.GRAB
                                },
                                bottomPadding = listBottomPadding
                            )
                        }

                        MainTab.LIBRARY -> {
                            LibraryTabContent(
                                videos = state.completedVideos,
                                tracks = state.completedAudio,
                                pickedFolders = state.pickedFolders,
                                selectedFolder = state.selectedFolderFilter,
                                isScanning = state.isScanningFolders,
                                currentlyPlayingId = playbackState.currentItem?.id,
                                isPlayingNow = playbackState.isPlaying,
                                localMediaRepository = viewModel.localMediaRepository,
                                audioMetadataExtractor = playbackController.metadataExtractor,
                                onSelectFolder = viewModel::selectFolderFilter,
                                onPickFolder = onPickFolder,
                                onPlayItem = { entity, playlist -> handleOpenCompleted(entity, playlist) },
                                onLongPressItem = { entity -> contextMenuTarget = entity },
                                bottomPadding = listBottomPadding
                            )
                        }

                        MainTab.SETTINGS -> {
                            val completed = state.downloads.map { it.download }.filter { it.status == DownloadStatus.COMPLETED }
                            val vidBytes = state.completedVideos.sumOf { it.totalBytes.coerceAtLeast(0L) }
                            val audBytes = state.completedAudio.sumOf { it.totalBytes.coerceAtLeast(0L) }
                            val othBytes = completed.filter {
                                it.category != DownloadCategory.VIDEO && it.category != DownloadCategory.AUDIO
                            }.sumOf { it.totalBytes.coerceAtLeast(0L) }

                            SettingsTabContent(
                                settings = state.settings,
                                pickedFolders = state.pickedFolders,
                                videoBytes = vidBytes,
                                audioBytes = audBytes,
                                otherBytes = othBytes,
                                isUpdatingYtDlp = state.isUpdatingYtDlp,
                                ytDlpStatus = state.ytDlpUpdateStatus,
                                onDefaultThreadsChange = viewModel::setDefaultThreads,
                                onMaxConcurrentChange = viewModel::setMaxConcurrent,
                                onWifiOnlyChange = viewModel::setWifiOnly,
                                onClipboardMonitorChange = viewModel::setClipboardMonitor,
                                onPickFolder = onPickFolder,
                                onRemoveFolder = viewModel::removePickedFolder,
                                onUpdateYtDlp = viewModel::updateYtDlp,
                                bottomPadding = listBottomPadding
                            )
                        }
                    }
                }
            }

            // Floating Bottom Dock (Closable Mini Player + 3-Tab Glass Bar)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .fillMaxWidth()
            ) {
                AnimatedVisibility(visible = hasMiniPlayer) {
                    MiniPlayerBar(
                        state = playbackState,
                        positionMsFlow = playbackController.positionMsFlow,
                        onExpand = {
                            if (playbackState.isVideo) {
                                playbackController.openVideoOverlay()
                            } else {
                                showNowPlayingSheet = true
                            }
                        },
                        onTogglePlayPause = playbackController::togglePlayPause,
                        onNext = playbackController::next,
                        onDismiss = playbackController::stopAndClear
                    )
                }

                LiquidGlassFloatingTabBar(
                    items = tabItems,
                    selectedIndex = currentTab.ordinal,
                    onSelect = { idx -> currentTab = MainTab.entries[idx] }
                )
            }
        }

        // Full-Screen Video Player Overlay (with PiP support)
        if (playbackState.isVideoFullscreenOpen && playbackState.currentItem != null) {
            BackHandler(enabled = !isInPipMode) {
                playbackController.closeVideoOverlay(pausePlayback = true)
            }
            VideoPlayerOverlay(
                playbackController = playbackController,
                equalizerEngine = playbackController.equalizerEngine,
                state = playbackState,
                isInPipMode = isInPipMode,
                onEnterPipNow = onEnterPipNow,
                onSwitchToAudio = {
                    playbackController.closeVideoOverlay(pausePlayback = false)
                    showNowPlayingSheet = true
                },
                onClose = { playbackController.closeVideoOverlay(pausePlayback = true) }
            )
        }
    }
    }

    // Tap-and-Hold File Context Options Sheet
    val menuFile = contextMenuTarget
    if (menuFile != null) {
        ModalBottomSheet(
            onDismissRequest = { contextMenuTarget = null },
            containerColor = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 4.dp)) {
                    Text(
                        text = menuFile.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${UrlClassifier.formatBytes(menuFile.totalBytes)} · ${menuFile.savePath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                AppleInsetGroup {
                    if (menuFile.status == DownloadStatus.COMPLETED && MediaPlaybackController.isPlayableMedia(menuFile)) {
                        ContextMenuRow(
                            icon = Icons.Rounded.PlayArrow,
                            label = "Play in BoltDM",
                            tint = MaterialTheme.colorScheme.primary
                        ) {
                            contextMenuTarget = null
                            handleOpenCompleted(menuFile, null)
                        }
                        HorizontalDivider(modifier = Modifier.padding(start = 52.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    }

                    if (menuFile.status == DownloadStatus.COMPLETED) {
                        ContextMenuRow(
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            label = "Open with Another App",
                            tint = MaterialTheme.colorScheme.onSurface
                        ) {
                            contextMenuTarget = null
                            onOpenExternalFile(menuFile)
                        }
                        HorizontalDivider(modifier = Modifier.padding(start = 52.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

                        ContextMenuRow(
                            icon = Icons.Rounded.Share,
                            label = "Share File",
                            tint = MaterialTheme.colorScheme.onSurface
                        ) {
                            contextMenuTarget = null
                            onShareFile(menuFile)
                        }
                        HorizontalDivider(modifier = Modifier.padding(start = 52.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    }

                    if (menuFile.url.startsWith("http", ignoreCase = true)) {
                        ContextMenuRow(
                            icon = Icons.Rounded.ContentCopy,
                            label = "Copy Download Link",
                            tint = MaterialTheme.colorScheme.onSurface
                        ) {
                            clipboard.setText(AnnotatedString(menuFile.url))
                            contextMenuTarget = null
                        }
                        HorizontalDivider(modifier = Modifier.padding(start = 52.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    }

                    ContextMenuRow(
                        icon = Icons.Rounded.DeleteOutline,
                        label = "Delete…",
                        tint = MaterialTheme.colorScheme.error
                    ) {
                        contextMenuTarget = null
                        deleteConfirmTarget = menuFile
                    }
                }
            }
        }
    }

    // Delete Confirmation Dialog (Remove from list vs Delete real file from device)
    val delTarget = deleteConfirmTarget
    if (delTarget != null) {
        val isLocalOnlyFile = delTarget.id < 0L
        var alsoDeleteStorage by remember(delTarget.id) { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { deleteConfirmTarget = null },
            title = {
                Text(
                    text = if (isLocalOnlyFile) "Delete File from Device?" else "Delete Download?",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (isLocalOnlyFile) {
                            "Permanently delete \"${delTarget.fileName}\" from your device storage? This cannot be undone."
                        } else {
                            "Remove \"${delTarget.fileName}\"?"
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )

                    if (!isLocalOnlyFile && delTarget.status == DownloadStatus.COMPLETED) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .bounceClick(0.98f) { alsoDeleteStorage = !alsoDeleteStorage },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = alsoDeleteStorage,
                                onCheckedChange = { alsoDeleteStorage = it }
                            )
                            Text(
                                text = "Also delete file from device storage",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (playbackState.currentItem?.id == delTarget.id) {
                            playbackController.stopAndClear()
                        }
                        viewModel.deleteItem(
                            entity = delTarget,
                            deleteFileFromDevice = if (isLocalOnlyFile) true else alsoDeleteStorage
                        )
                        deleteConfirmTarget = null
                    }
                ) {
                    Text(
                        text = if (isLocalOnlyFile || alsoDeleteStorage) "Delete File" else "Remove from List",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showNowPlayingSheet && playbackState.currentItem != null) {
        NowPlayingSheet(
            state = playbackState,
            positionMsFlow = playbackController.positionMsFlow,
            equalizerEngine = playbackController.equalizerEngine,
            onDismiss = { showNowPlayingSheet = false },
            onSwitchToVideo = {
                showNowPlayingSheet = false
                playbackController.openVideoOverlay()
            },
            onTogglePlayPause = playbackController::togglePlayPause,
            onSeekTo = playbackController::seekTo,
            onPrevious = playbackController::previous,
            onNext = playbackController::next,
            onToggleShuffle = playbackController::toggleShuffle,
            onCycleRepeat = playbackController::cycleRepeatMode,
            onCycleSpeed = playbackController::cyclePlaybackSpeed,
            onSelectQueueIndex = playbackController::playQueueIndex
        )
    }

    if (showAddSheet) {
        AddDownloadSheet(
            initialUrl = addSheetInitialUrl,
            settings = state.settings,
            onDismiss = { showAddSheet = false },
            onOpenInBrowser = { targetUrl ->
                showAddSheet = false
                browserInitialUrl = targetUrl
                currentTab = MainTab.BROWSER
            },
            onConfirm = { url, name, threads, category, quality ->
                showAddSheet = false
                viewModel.addDownload(
                    url = url,
                    customFileName = name,
                    threadCount = threads,
                    categoryOverride = category,
                    qualityPreset = quality
                )
            }
        )
    }
}

@Composable
private fun ContextMenuRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .bounceClick(0.985f, onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        Spacer(modifier = Modifier.width(14.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge, color = tint)
    }
}

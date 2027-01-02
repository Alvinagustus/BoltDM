package com.boltdm.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.boltdm.app.data.LocalMediaFolder
import com.boltdm.app.data.LocalMediaRepository
import com.boltdm.app.data.SettingsRepository
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.db.DownloadWithSegments
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadStatus
import com.boltdm.app.data.model.UserSettings
import com.boltdm.app.data.model.VideoQualityPreset
import com.boltdm.app.engine.UrlClassifier
import com.boltdm.app.service.DownloadManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class FilterTab(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    COMPLETED("Done"),
    VIDEO("Video"),
    AUDIO("Audio"),
    DOCUMENT("Docs"),
    COMPRESSED("Archives"),
    PROGRAM("Apps")
}

private data class LocalScanState(
    val folders: List<LocalMediaFolder> = emptyList(),
    val localVideos: List<DownloadEntity> = emptyList(),
    val localAudio: List<DownloadEntity> = emptyList(),
    val isScanning: Boolean = false
)

data class DownloadUiState(
    val downloads: List<DownloadWithSegments> = emptyList(),
    val completedVideos: List<DownloadEntity> = emptyList(),
    val completedAudio: List<DownloadEntity> = emptyList(),
    val pickedFolders: List<LocalMediaFolder> = emptyList(),
    val selectedFolderFilter: String? = null,
    val isScanningFolders: Boolean = false,
    val selectedTab: FilterTab = FilterTab.ALL,
    val searchQuery: String = "",
    val totalActiveCount: Int = 0,
    val totalSpeedBytesPerSec: Long = 0L,
    val settings: UserSettings = UserSettings(),
    val detectedClipboardUrl: String? = null,
    val ytDlpUpdateStatus: String? = null,
    val isUpdatingYtDlp: Boolean = false
)

class DownloadViewModel(
    private val downloadManager: DownloadManager,
    private val settingsRepository: SettingsRepository,
    val localMediaRepository: LocalMediaRepository
) : ViewModel() {

    private val selectedTab = MutableStateFlow(FilterTab.ALL)
    private val searchQuery = MutableStateFlow("")
    private val detectedClipboardUrl = MutableStateFlow<String?>(null)
    private val dismissedClipboardUrls = mutableSetOf<String>()
    private val ytDlpStatus = MutableStateFlow<Pair<Boolean, String?>>(false to null)
    private val localScanState = MutableStateFlow(LocalScanState())
    private val selectedFolderFilter = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            settingsRepository.pickedFoldersFlow.collectLatest { uris ->
                scanPickedFolders(uris)
            }
        }
    }

    private suspend fun scanPickedFolders(uris: Set<String>) {
        if (uris.isEmpty()) {
            localScanState.value = LocalScanState()
            return
        }
        localScanState.value = localScanState.value.copy(isScanning = true)
        val (folders, videos, audios) = localMediaRepository.scanFolders(uris)
        localScanState.value = LocalScanState(
            folders = folders,
            localVideos = videos,
            localAudio = audios,
            isScanning = false
        )
    }

    val uiState: StateFlow<DownloadUiState> = combine(
        downloadManager.downloadsFlow,
        settingsRepository.settingsFlow,
        selectedTab,
        searchQuery,
        detectedClipboardUrl,
        ytDlpStatus,
        localScanState,
        selectedFolderFilter
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val allDownloads = values[0] as List<DownloadWithSegments>
        val settings = values[1] as UserSettings
        val tab = values[2] as FilterTab
        val query = values[3] as String
        val clipUrl = values[4] as String?
        @Suppress("UNCHECKED_CAST")
        val ytStatusPair = values[5] as Pair<Boolean, String?>
        val (updating, updateMsg) = ytStatusPair
        val localState = values[6] as LocalScanState
        val folderFilter = values[7] as String?

        val active = allDownloads.filter { it.download.status.isActive }
        val appVideos = allDownloads
            .map { it.download }
            .filter { it.status == DownloadStatus.COMPLETED && it.category == DownloadCategory.VIDEO }
        val appAudio = allDownloads
            .map { it.download }
            .filter { it.status == DownloadStatus.COMPLETED && it.category == DownloadCategory.AUDIO }

        val mergedVideos = when (folderFilter) {
            null -> (appVideos + localState.localVideos).distinctBy { "${it.fileName.lowercase()}_${it.totalBytes}" }
            FOLDER_FILTER_DOWNLOADED -> appVideos
            else -> localState.localVideos.filter { it.referer == folderFilter }
        }
        val mergedAudio = when (folderFilter) {
            null -> (appAudio + localState.localAudio).distinctBy { "${it.fileName.lowercase()}_${it.totalBytes}" }
            FOLDER_FILTER_DOWNLOADED -> appAudio
            else -> localState.localAudio.filter { it.referer == folderFilter }
        }

        val filtered = allDownloads.filter { item ->
            val d = item.download
            val matchesTab = when (tab) {
                FilterTab.ALL -> true
                FilterTab.ACTIVE -> d.status.isActive || d.status == DownloadStatus.PAUSED
                FilterTab.COMPLETED -> d.status == DownloadStatus.COMPLETED
                FilterTab.VIDEO -> d.category == DownloadCategory.VIDEO
                FilterTab.AUDIO -> d.category == DownloadCategory.AUDIO
                FilterTab.DOCUMENT -> d.category == DownloadCategory.DOCUMENT
                FilterTab.COMPRESSED -> d.category == DownloadCategory.COMPRESSED
                FilterTab.PROGRAM -> d.category == DownloadCategory.PROGRAM
            }
            val matchesQuery = query.isBlank() ||
                d.fileName.contains(query, ignoreCase = true) ||
                d.url.contains(query, ignoreCase = true)
            matchesTab && matchesQuery
        }

        DownloadUiState(
            downloads = filtered,
            completedVideos = mergedVideos,
            completedAudio = mergedAudio,
            pickedFolders = localState.folders,
            selectedFolderFilter = folderFilter,
            isScanningFolders = localState.isScanning,
            selectedTab = tab,
            searchQuery = query,
            totalActiveCount = active.size,
            totalSpeedBytesPerSec = active.sumOf { it.download.speedBytesPerSec },
            settings = settings,
            detectedClipboardUrl = clipUrl,
            ytDlpUpdateStatus = updateMsg,
            isUpdatingYtDlp = updating
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DownloadUiState()
    )

    fun selectTab(tab: FilterTab) {
        selectedTab.value = tab
    }

    fun selectFolderFilter(folderName: String?) {
        selectedFolderFilter.value = folderName
    }

    fun addPickedFolder(treeUri: String) {
        viewModelScope.launch {
            settingsRepository.addPickedFolder(treeUri)
        }
    }

    fun removePickedFolder(treeUri: String) {
        viewModelScope.launch {
            settingsRepository.removePickedFolder(treeUri)
            selectedFolderFilter.value = null
        }
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun onClipboardTextDetected(rawText: String?) {
        if (!uiState.value.settings.clipboardMonitorEnabled) return
        val extracted = UrlClassifier.extractUrlFromText(rawText) ?: return
        if (!UrlClassifier.isValidHttpUrl(extracted)) return
        if (extracted in dismissedClipboardUrls) return
        val alreadyQueued = uiState.value.downloads.any { it.download.url == extracted }
        if (!alreadyQueued) {
            detectedClipboardUrl.value = extracted
        }
    }

    fun dismissClipboardBanner() {
        detectedClipboardUrl.value?.let { dismissedClipboardUrls.add(it) }
        detectedClipboardUrl.value = null
    }

    fun addDownload(
        url: String,
        customFileName: String? = null,
        threadCount: Int? = null,
        categoryOverride: DownloadCategory? = null,
        qualityPreset: VideoQualityPreset? = null,
        referer: String? = null,
        cookie: String? = null
    ) {
        viewModelScope.launch {
            if (url == detectedClipboardUrl.value) {
                dismissedClipboardUrls.add(url)
                detectedClipboardUrl.value = null
            }
            downloadManager.enqueue(
                rawUrl = url,
                customFileName = customFileName,
                threadCount = threadCount,
                categoryOverride = categoryOverride,
                qualityPreset = qualityPreset,
                referer = referer,
                cookie = cookie
            )
        }
    }

    fun pause(id: Long) = downloadManager.pause(id)
    fun resume(id: Long) = downloadManager.resume(id)
    fun cancel(id: Long) = downloadManager.cancel(id)
    fun delete(id: Long, deleteFile: Boolean = false) = downloadManager.delete(id, deleteFile)

    fun deleteItem(entity: DownloadEntity, deleteFileFromDevice: Boolean) {
        viewModelScope.launch {
            if (entity.id > 0L) {
                downloadManager.delete(entity.id, deleteFile = deleteFileFromDevice)
            } else if (deleteFileFromDevice) {
                localMediaRepository.deleteLocalFile(entity)
                val uris = localScanState.value.folders.map { it.treeUri }.toSet()
                scanPickedFolders(uris)
            }
        }
    }

    fun pauseAll() = downloadManager.pauseAll()
    fun resumeAll() = downloadManager.resumeAll()
    fun clearCompleted() = downloadManager.clearCompleted()

    fun setDefaultThreads(threads: Int) {
        viewModelScope.launch { settingsRepository.updateDefaultThreads(threads) }
    }

    fun setMaxConcurrent(count: Int) {
        viewModelScope.launch { settingsRepository.updateMaxConcurrent(count) }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.updateWifiOnly(enabled) }
    }

    fun setClipboardMonitor(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateClipboardMonitor(enabled)
            if (!enabled) detectedClipboardUrl.value = null
        }
    }

    fun setDefaultQuality(preset: VideoQualityPreset) {
        viewModelScope.launch { settingsRepository.updateDefaultQuality(preset) }
    }

    fun updateYtDlp() {
        viewModelScope.launch {
            ytDlpStatus.value = true to "Updating yt-dlp…"
            val result = runCatching { downloadManager.updateYtDlp() }
                .fold(
                    onSuccess = { "yt-dlp status: $it" },
                    onFailure = { "Update failed: ${it.message}" }
                )
            ytDlpStatus.value = false to result
        }
    }

    companion object {
        const val FOLDER_FILTER_DOWNLOADED = "__BOLTDM_DOWNLOADED__"
    }

    class Factory(
        private val downloadManager: DownloadManager,
        private val settingsRepository: SettingsRepository,
        private val localMediaRepository: LocalMediaRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DownloadViewModel(downloadManager, settingsRepository, localMediaRepository) as T
        }
    }
}

package com.boltdm.app.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.model.DownloadCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

enum class PlaybackRepeatMode {
    OFF, ALL, ONE
}

data class PlaybackState(
    val currentItem: DownloadEntity? = null,
    val currentMetadata: AudioTrackMetadata? = null,
    val queue: List<DownloadEntity> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isVideo: Boolean = false,
    val isVideoFullscreenOpen: Boolean = false,
    val pipEnabled: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val repeatMode: PlaybackRepeatMode = PlaybackRepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Shared ExoPlayer (AndroidX Media3) controller supporting both built-in Video playback
 * and persistent background Music playback with metadata extraction, hardware Equalizer,
 * and lock-screen notification controls.
 */
class MediaPlaybackController(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var progressJob: Job? = null

    val metadataExtractor = AudioMetadataExtractor(appContext)
    val equalizerEngine = AudioEqualizerEngine()

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                equalizerEngine.attachToSession(audioSessionId)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
                if (isPlaying) {
                    if (exoPlayer.audioSessionId > 0) {
                        equalizerEngine.attachToSession(exoPlayer.audioSessionId)
                    }
                    startProgressTicker()
                } else {
                    stopProgressTicker()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && exoPlayer.audioSessionId > 0) {
                    equalizerEngine.attachToSession(exoPlayer.audioSessionId)
                }
                _state.update {
                    it.copy(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        durationMs = exoPlayer.duration.coerceAtLeast(0L),
                        positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                    )
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val index = exoPlayer.currentMediaItemIndex
                val nextItem = _state.value.queue.getOrNull(index)
                _state.update { s ->
                    s.copy(
                        currentIndex = index,
                        currentItem = nextItem ?: s.currentItem,
                        currentMetadata = nextItem?.let { metadataExtractor.getCached(it) },
                        isVideo = nextItem?.let { isVideoFile(it) } ?: s.isVideo,
                        positionMs = 0L,
                        durationMs = exoPlayer.duration.coerceAtLeast(0L),
                        errorMessage = null
                    )
                }
                if (nextItem != null && !isVideoFile(nextItem)) {
                    loadMetadataFor(nextItem)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = error.localizedMessage ?: "Unable to play this media file"
                    )
                }
            }
        })
    }

    private fun loadMetadataFor(item: DownloadEntity) {
        scope.launch {
            val meta = metadataExtractor.extract(item)
            if (_state.value.currentItem?.id == item.id) {
                _state.update { it.copy(currentMetadata = meta) }
            }
        }
    }

    fun playItem(item: DownloadEntity, playlist: List<DownloadEntity> = listOf(item)) {
        val validQueue = playlist.ifEmpty { listOf(item) }
        val startIndex = validQueue.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        val chosen = validQueue.getOrElse(startIndex) { item }
        val isVideo = isVideoFile(chosen)

        scope.launch {
            val chosenMeta = if (!isVideo) metadataExtractor.extract(chosen) else null
            val mediaItems = validQueue.mapNotNull { entity ->
                resolveMediaUri(entity)?.let { uri ->
                    val meta = if (entity.id == chosen.id) chosenMeta else metadataExtractor.getCached(entity)
                    val cleanTitle = meta?.title ?: entity.fileName.substringBeforeLast('.').ifBlank { entity.fileName }
                    val mdBuilder = androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(cleanTitle)
                        .setArtist(meta?.artist ?: entity.statusDetail ?: "BoltDM")
                    if (!meta?.album.isNullOrBlank()) {
                        mdBuilder.setAlbumTitle(meta?.album)
                    }
                    meta?.artwork?.let { bmp ->
                        val stream = java.io.ByteArrayOutputStream()
                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, stream)
                        mdBuilder.setArtworkData(
                            stream.toByteArray(),
                            androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER
                        )
                    }
                    MediaItem.Builder()
                        .setMediaId(entity.id.toString())
                        .setUri(uri)
                        .setMediaMetadata(mdBuilder.build())
                        .build()
                }
            }

            if (mediaItems.isEmpty()) {
                _state.update {
                    it.copy(errorMessage = "Media file could not be located on storage")
                }
                return@launch
            }

            val safeIndex = startIndex.coerceIn(0, mediaItems.lastIndex)
            val activeEntity = validQueue[safeIndex]

            _state.update {
                it.copy(
                    currentItem = activeEntity,
                    currentMetadata = chosenMeta,
                    queue = validQueue,
                    currentIndex = safeIndex,
                    isVideo = isVideo,
                    isVideoFullscreenOpen = isVideo,
                    positionMs = 0L,
                    durationMs = 0L,
                    errorMessage = null
                )
            }

            exoPlayer.setMediaItems(mediaItems, safeIndex, 0L)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true

            if (isVideo) {
                com.boltdm.app.service.MusicPlaybackService.stop(appContext)
            } else {
                com.boltdm.app.service.MusicPlaybackService.start(appContext)
            }
        }
    }

    fun togglePipEnabled() {
        _state.update { it.copy(pipEnabled = !it.pipEnabled) }
    }

    fun pauseIfPlaying() {
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        }
    }

    fun playQueueIndex(index: Int) {
        if (index in 0 until exoPlayer.mediaItemCount) {
            exoPlayer.seekTo(index, 0L)
            exoPlayer.playWhenReady = true
        }
    }

    fun openVideoOverlay() {
        if (_state.value.currentItem != null && _state.value.isVideo) {
            _state.update { it.copy(isVideoFullscreenOpen = true) }
        }
    }

    fun closeVideoOverlay(pausePlayback: Boolean = true) {
        if (pausePlayback) {
            exoPlayer.pause()
        }
        _state.update { it.copy(isVideoFullscreenOpen = false) }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.seekTo(0L)
            }
            exoPlayer.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceIn(0L, exoPlayer.duration.coerceAtLeast(0L))
        exoPlayer.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun skipForward(deltaMs: Long = 10_000L) {
        seekTo(exoPlayer.currentPosition + deltaMs)
    }

    fun skipBackward(deltaMs: Long = 10_000L) {
        seekTo(exoPlayer.currentPosition - deltaMs)
    }

    fun next() {
        if (exoPlayer.hasNextMediaItem()) {
            exoPlayer.seekToNextMediaItem()
            exoPlayer.play()
        }
    }

    fun previous() {
        if (exoPlayer.currentPosition > 3_000L) {
            exoPlayer.seekTo(0L)
        } else if (exoPlayer.hasPreviousMediaItem()) {
            exoPlayer.seekToPreviousMediaItem()
            exoPlayer.play()
        }
    }

    fun cyclePlaybackSpeed() {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val current = _state.value.playbackSpeed
        val nextSpeed = speeds.firstOrNull { it > current + 0.01f } ?: speeds.first()
        exoPlayer.playbackParameters = PlaybackParameters(nextSpeed)
        _state.update { it.copy(playbackSpeed = nextSpeed) }
    }

    fun cycleRepeatMode() {
        val nextMode = when (_state.value.repeatMode) {
            PlaybackRepeatMode.OFF -> PlaybackRepeatMode.ALL
            PlaybackRepeatMode.ALL -> PlaybackRepeatMode.ONE
            PlaybackRepeatMode.ONE -> PlaybackRepeatMode.OFF
        }
        exoPlayer.repeatMode = when (nextMode) {
            PlaybackRepeatMode.OFF -> Player.REPEAT_MODE_OFF
            PlaybackRepeatMode.ALL -> Player.REPEAT_MODE_ALL
            PlaybackRepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
        _state.update { it.copy(repeatMode = nextMode) }
    }

    fun toggleShuffle() {
        val next = !_state.value.shuffleEnabled
        exoPlayer.shuffleModeEnabled = next
        _state.update { it.copy(shuffleEnabled = next) }
    }

    data class TrackOption(
        val groupIndex: Int,
        val trackIndex: Int,
        val label: String,
        val isSelected: Boolean
    )

    fun getTracks(trackType: Int): List<TrackOption> {
        val result = mutableListOf<TrackOption>()
        val groups = exoPlayer.currentTracks.groups
        groups.forEachIndexed { gIdx, group ->
            if (group.type == trackType) {
                for (tIdx in 0 until group.length) {
                    if (group.isTrackSupported(tIdx)) {
                        val fmt = group.getTrackFormat(tIdx)
                        val lang = fmt.language?.uppercase(Locale.US)
                        val lbl = fmt.label
                        val title = listOfNotNull(lbl, lang).distinct().joinToString(" • ")
                            .ifBlank { "Track ${result.size + 1}" }
                        result += TrackOption(
                            groupIndex = gIdx,
                            trackIndex = tIdx,
                            label = title,
                            isSelected = group.isTrackSelected(tIdx)
                        )
                    }
                }
            }
        }
        return result
    }

    fun selectTrack(trackType: Int, groupIndex: Int, trackIndex: Int) {
        val group = exoPlayer.currentTracks.groups.getOrNull(groupIndex) ?: return
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(trackType, false)
            .setOverrideForType(
                androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, listOf(trackIndex))
            )
        exoPlayer.trackSelectionParameters = builder.build()
    }

    fun disableTrackType(trackType: Int) {
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(trackType, true)
        exoPlayer.trackSelectionParameters = builder.build()
    }

    fun stopAndClear() {
        stopProgressTicker()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        com.boltdm.app.service.MusicPlaybackService.stop(appContext)
        _state.value = PlaybackState(pipEnabled = _state.value.pipEnabled)
    }

    private fun startProgressTicker() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (isActive) {
                _state.update {
                    it.copy(
                        positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                        durationMs = exoPlayer.duration.coerceAtLeast(0L)
                    )
                }
                delay(300L)
            }
        }
    }

    private fun stopProgressTicker() {
        progressJob?.cancel()
        progressJob = null
    }

    companion object {
        fun isPlayableMedia(item: DownloadEntity): Boolean =
            item.category == DownloadCategory.VIDEO || item.category == DownloadCategory.AUDIO

        fun isVideoFile(item: DownloadEntity): Boolean =
            item.category == DownloadCategory.VIDEO

        fun resolveMediaUri(item: DownloadEntity): Uri? {
            if (!item.publishedUri.isNullOrBlank()) {
                return Uri.parse(item.publishedUri)
            }
            val file = File(item.savePath)
            return if (file.exists()) Uri.fromFile(file) else null
        }

        fun formatTimeMs(ms: Long): String {
            if (ms <= 0L) return "0:00"
            val totalSeconds = ms / 1000L
            val hrs = totalSeconds / 3600L
            val mins = (totalSeconds % 3600L) / 60L
            val secs = totalSeconds % 60L
            return if (hrs > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
            } else {
                String.format(Locale.US, "%d:%02d", mins, secs)
            }
        }
    }
}

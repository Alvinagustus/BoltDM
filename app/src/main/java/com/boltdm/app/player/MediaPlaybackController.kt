package com.boltdm.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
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

enum class VideoDecoderMode(val badge: String, val title: String, val description: String) {
    HW_PLUS("HW+", "HW+ (Hybrid)", "Hardware accelerated with automatic software fallback"),
    HW("HW", "HW (Hardware)", "Pure hardware codec — lowest battery & smoothest 4K"),
    SW("SW", "SW (Software)", "Software video decoding — fixes glitches or unsupported HW profiles")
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
    val decoderMode: VideoDecoderMode = VideoDecoderMode.HW_PLUS,
    val playerRevision: Int = 0,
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
 * (with live HW / HW+ / SW decoder switching and per-video resume position memory)
 * and persistent background Music playback with metadata extraction, hardware Equalizer,
 * and lock-screen notification controls.
 */
@OptIn(UnstableApi::class)
class MediaPlaybackController(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var progressJob: Job? = null

    private val prefs = appContext.getSharedPreferences("boltdm_player_prefs", Context.MODE_PRIVATE)
    private val positionPrefs = appContext.getSharedPreferences("boltdm_playback_positions", Context.MODE_PRIVATE)

    val metadataExtractor = AudioMetadataExtractor(appContext)
    val equalizerEngine = AudioEqualizerEngine()

    private val initialDecoderMode: VideoDecoderMode = prefs.getString(KEY_DECODER_MODE, null)
        ?.let { runCatching { VideoDecoderMode.valueOf(it) }.getOrNull() }
        ?: VideoDecoderMode.HW_PLUS

    private val _state = MutableStateFlow(PlaybackState(decoderMode = initialDecoderMode))
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** High-frequency playback position stream isolated from [state] to prevent root UI recompositions. */
    private val _positionMs = MutableStateFlow(0L)
    val positionMsFlow: StateFlow<Long> = _positionMs.asStateFlow()

    var exoPlayer: ExoPlayer = buildExoPlayer(initialDecoderMode)
        private set

    private var lastPositionSaveMs = 0L

    private val playerListener = object : Player.Listener {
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
                saveCurrentVideoPosition()
                stopProgressTicker()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY && exoPlayer.audioSessionId > 0) {
                equalizerEngine.attachToSession(exoPlayer.audioSessionId)
            }
            if (playbackState == Player.STATE_ENDED) {
                clearSavedVideoPosition(_state.value.currentItem)
            }
            _positionMs.value = exoPlayer.currentPosition.coerceAtLeast(0L)
            _state.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                )
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            saveCurrentVideoPosition()
            val index = exoPlayer.currentMediaItemIndex
            val nextItem = _state.value.queue.getOrNull(index)
            _positionMs.value = exoPlayer.currentPosition.coerceAtLeast(0L)
            _state.update { s ->
                s.copy(
                    currentIndex = index,
                    currentItem = nextItem ?: s.currentItem,
                    currentMetadata = nextItem?.let { metadataExtractor.getCached(it) },
                    isVideo = nextItem?.let { isVideoFile(it) } ?: s.isVideo,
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
    }

    init {
        exoPlayer.addListener(playerListener)
    }

    private fun buildExoPlayer(mode: VideoDecoderMode): ExoPlayer {
        val renderersFactory = DefaultRenderersFactory(appContext).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            when (mode) {
                VideoDecoderMode.HW -> {
                    setEnableDecoderFallback(false)
                    setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                            mimeType,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder
                        )
                        if (mimeType.startsWith("video/")) {
                            val hw = all.filter { it.hardwareAccelerated }
                            hw.ifEmpty { all }
                        } else {
                            all
                        }
                    }
                }
                VideoDecoderMode.HW_PLUS -> {
                    setEnableDecoderFallback(true)
                }
                VideoDecoderMode.SW -> {
                    setEnableDecoderFallback(true)
                    setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                            mimeType,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder
                        )
                        if (mimeType.startsWith("video/")) {
                            val sw = all.filter { it.softwareOnly }
                            sw.ifEmpty { all }
                        } else {
                            all
                        }
                    }
                }
            }
        }

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    /**
     * Hot-switches the active ExoPlayer video decoder between HW, HW+, and SW
     * while preserving exact queue, position, speed, repeat, shuffle, and play state.
     */
    fun setVideoDecoderMode(mode: VideoDecoderMode) {
        if (_state.value.decoderMode == mode) return
        prefs.edit().putString(KEY_DECODER_MODE, mode.name).apply()

        val oldPlayer = exoPlayer
        val savedPosition = oldPlayer.currentPosition.coerceAtLeast(0L)
        val savedIndex = oldPlayer.currentMediaItemIndex.coerceAtLeast(0)
        val wasPlaying = oldPlayer.playWhenReady
        val savedVolume = oldPlayer.volume
        val savedSpeed = _state.value.playbackSpeed
        val savedRepeat = oldPlayer.repeatMode
        val savedShuffle = oldPlayer.shuffleModeEnabled

        val savedMediaItems = buildList {
            for (i in 0 until oldPlayer.mediaItemCount) {
                add(oldPlayer.getMediaItemAt(i))
            }
        }

        stopProgressTicker()
        oldPlayer.removeListener(playerListener)
        oldPlayer.release()

        val nextPlayer = buildExoPlayer(mode)
        nextPlayer.addListener(playerListener)
        nextPlayer.volume = savedVolume
        nextPlayer.playbackParameters = PlaybackParameters(savedSpeed)
        nextPlayer.repeatMode = savedRepeat
        nextPlayer.shuffleModeEnabled = savedShuffle

        exoPlayer = nextPlayer

        if (savedMediaItems.isNotEmpty()) {
            val safeIdx = savedIndex.coerceIn(0, savedMediaItems.lastIndex)
            nextPlayer.setMediaItems(savedMediaItems, safeIdx, savedPosition)
            nextPlayer.prepare()
            nextPlayer.playWhenReady = wasPlaying
        }

        _state.update {
            it.copy(
                decoderMode = mode,
                playerRevision = it.playerRevision + 1,
                positionMs = savedPosition,
                errorMessage = null
            )
        }
    }

    private fun positionKey(item: DownloadEntity): String =
        item.publishedUri?.takeIf { it.isNotBlank() } ?: item.savePath

    private fun getSavedVideoPosition(item: DownloadEntity): Long {
        if (!isVideoFile(item)) return 0L
        val saved = positionPrefs.getLong(positionKey(item), 0L)
        return if (saved >= RESUME_MIN_POSITION_MS) saved else 0L
    }

    private fun saveCurrentVideoPosition() {
        val current = _state.value.currentItem ?: return
        if (!isVideoFile(current)) return
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = exoPlayer.duration.coerceAtLeast(0L)
        val key = positionKey(current)
        if (pos < RESUME_MIN_POSITION_MS || (dur > 10_000L && pos >= dur - RESUME_END_THRESHOLD_MS)) {
            positionPrefs.edit().remove(key).apply()
        } else {
            positionPrefs.edit().putLong(key, pos).apply()
        }
    }

    private fun clearSavedVideoPosition(item: DownloadEntity?) {
        if (item == null || !isVideoFile(item)) return
        positionPrefs.edit().remove(positionKey(item)).apply()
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
        saveCurrentVideoPosition()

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
            val resumePosMs = getSavedVideoPosition(activeEntity)
            _positionMs.value = resumePosMs

            _state.update {
                it.copy(
                    currentItem = activeEntity,
                    currentMetadata = chosenMeta,
                    queue = validQueue,
                    currentIndex = safeIndex,
                    isVideo = isVideo,
                    isVideoFullscreenOpen = isVideo,
                    positionMs = resumePosMs,
                    durationMs = 0L,
                    errorMessage = null
                )
            }

            exoPlayer.setMediaItems(mediaItems, safeIndex, resumePosMs)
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
        saveCurrentVideoPosition()
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        }
    }

    fun playQueueIndex(index: Int) {
        saveCurrentVideoPosition()
        if (index in 0 until exoPlayer.mediaItemCount) {
            val targetItem = _state.value.queue.getOrNull(index)
            val resumePos = targetItem?.let { getSavedVideoPosition(it) } ?: 0L
            exoPlayer.seekTo(index, resumePos)
            exoPlayer.playWhenReady = true
        }
    }

    fun openVideoOverlay() {
        if (_state.value.currentItem != null && _state.value.isVideo) {
            _state.update { it.copy(isVideoFullscreenOpen = true) }
        }
    }

    fun closeVideoOverlay(pausePlayback: Boolean = true) {
        saveCurrentVideoPosition()
        if (pausePlayback) {
            exoPlayer.pause()
        }
        _state.update { it.copy(isVideoFullscreenOpen = false) }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) {
            saveCurrentVideoPosition()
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
        _positionMs.value = clamped
        saveCurrentVideoPosition()
    }

    fun skipForward(deltaMs: Long = 10_000L) {
        seekTo(exoPlayer.currentPosition + deltaMs)
    }

    fun skipBackward(deltaMs: Long = 10_000L) {
        seekTo(exoPlayer.currentPosition - deltaMs)
    }

    fun next() {
        saveCurrentVideoPosition()
        if (exoPlayer.hasNextMediaItem()) {
            exoPlayer.seekToNextMediaItem()
            exoPlayer.play()
        }
    }

    fun previous() {
        if (exoPlayer.currentPosition > 3_000L) {
            exoPlayer.seekTo(0L)
            _positionMs.value = 0L
        } else if (exoPlayer.hasPreviousMediaItem()) {
            saveCurrentVideoPosition()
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
        saveCurrentVideoPosition()
        stopProgressTicker()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        com.boltdm.app.service.MusicPlaybackService.stop(appContext)
        _positionMs.value = 0L
        _state.value = PlaybackState(
            pipEnabled = _state.value.pipEnabled,
            decoderMode = _state.value.decoderMode,
            playerRevision = _state.value.playerRevision
        )
    }

    private fun startProgressTicker() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (isActive) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration.coerceAtLeast(0L)
                _positionMs.value = pos
                if (dur != _state.value.durationMs) {
                    _state.update { it.copy(durationMs = dur) }
                }
                val now = System.currentTimeMillis()
                if (_state.value.isVideo && now - lastPositionSaveMs >= 3_000L) {
                    lastPositionSaveMs = now
                    saveCurrentVideoPosition()
                }
                delay(250L)
            }
        }
    }

    private fun stopProgressTicker() {
        progressJob?.cancel()
        progressJob = null
    }

    companion object {
        private const val KEY_DECODER_MODE = "video_decoder_mode"
        private const val RESUME_MIN_POSITION_MS = 3_000L
        private const val RESUME_END_THRESHOLD_MS = 5_000L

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

package com.boltdm.app.data.model

enum class DownloadStatus {
    QUEUED,
    PROBING,
    DOWNLOADING,
    MERGING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELED;

    val isActive: Boolean
        get() = this == QUEUED || this == PROBING || this == DOWNLOADING || this == MERGING

    val canPause: Boolean
        get() = this == QUEUED || this == PROBING || this == DOWNLOADING

    val canResume: Boolean
        get() = this == PAUSED || this == FAILED || this == CANCELED
}

enum class SegmentStatus {
    PENDING,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED
}

enum class DownloadCategory(val displayName: String, val folderName: String) {
    VIDEO("Video", "Video"),
    AUDIO("Audio", "Audio"),
    DOCUMENT("Documents", "Documents"),
    COMPRESSED("Compressed", "Compressed"),
    PROGRAM("Apps", "Apps"),
    OTHER("Other", "Other")
}

enum class DownloadSourceType(val label: String) {
    DIRECT("Direct"),
    HLS("HLS Stream"),
    SOCIAL_MEDIA("Video Site")
}

enum class VideoQualityPreset(val label: String, val ytDlpFormat: String) {
    BEST("Best Available", "bestvideo+bestaudio/best"),
    P1080("1080p HD", "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best"),
    P720("720p HD", "bestvideo[height<=720]+bestaudio/best[height<=720]/best"),
    P480("480p SD", "bestvideo[height<=480]+bestaudio/best[height<=480]/best"),
    AUDIO_BEST_ORIGINAL(
        "Best Original (Lossless / M4A / Opus)",
        "bestaudio[ext=flac]/bestaudio[acodec=flac]/bestaudio[ext=wav]/bestaudio[ext=m4a]/bestaudio/best"
    ),
    AUDIO_LOSSLESS(
        "Lossless (FLAC)",
        "bestaudio[ext=flac]/bestaudio[acodec=flac]/bestaudio[acodec=alac]/bestaudio[ext=wav]/bestaudio/best"
    ),
    AUDIO_ONLY("MP3 320k (Universal)", "bestaudio/best");

    val isAudioOnly: Boolean
        get() = this == AUDIO_ONLY || this == AUDIO_BEST_ORIGINAL || this == AUDIO_LOSSLESS
}

data class UserSettings(
    val defaultThreads: Int = 8,
    val maxConcurrentDownloads: Int = 3,
    val wifiOnly: Boolean = false,
    val clipboardMonitorEnabled: Boolean = true,
    val defaultQuality: VideoQualityPreset = VideoQualityPreset.BEST
)

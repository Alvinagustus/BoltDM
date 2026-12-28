package com.boltdm.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import com.boltdm.app.data.model.DownloadStatus
import com.boltdm.app.data.model.VideoQualityPreset

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val url: String,
    val resolvedUrl: String? = null,
    val fileName: String,
    val savePath: String,
    val publishedUri: String? = null,
    val mimeType: String? = null,
    val category: DownloadCategory = DownloadCategory.OTHER,
    val sourceType: DownloadSourceType = DownloadSourceType.DIRECT,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val threadCount: Int = 8,
    val supportsRange: Boolean = false,
    val qualityPreset: VideoQualityPreset = VideoQualityPreset.BEST,
    val progressPercent: Float = 0f,
    val statusDetail: String? = null,
    val referer: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

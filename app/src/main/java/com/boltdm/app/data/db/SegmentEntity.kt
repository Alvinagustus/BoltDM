package com.boltdm.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import com.boltdm.app.data.model.SegmentStatus

@Entity(
    tableName = "download_segments",
    primaryKeys = ["downloadId", "segmentIndex"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["downloadId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["downloadId"])]
)
data class SegmentEntity(
    val downloadId: Long,
    val segmentIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long = 0L,
    val status: SegmentStatus = SegmentStatus.PENDING
) {
    val totalBytes: Long
        get() = if (endByte >= startByte) (endByte - startByte + 1L) else -1L

    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            if (status == SegmentStatus.COMPLETED) 1f else 0f
        }
}

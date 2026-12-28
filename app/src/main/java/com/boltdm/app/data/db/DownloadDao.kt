package com.boltdm.app.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import com.boltdm.app.data.model.DownloadStatus
import com.boltdm.app.data.model.SegmentStatus
import kotlinx.coroutines.flow.Flow

data class DownloadWithSegments(
    @Embedded val download: DownloadEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "downloadId"
    )
    val segments: List<SegmentEntity>
)

@Dao
interface DownloadDao {

    @Transaction
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAllWithSegments(): Flow<List<DownloadWithSegments>>

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: Long): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE status IN (:statuses) ORDER BY createdAt ASC")
    suspend fun getByStatuses(statuses: List<DownloadStatus>): List<DownloadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDownload(download: DownloadEntity): Long

    @Update
    suspend fun updateDownload(download: DownloadEntity)

    @Query(
        """
        UPDATE downloads
        SET status = :status,
            statusDetail = :statusDetail,
            errorMessage = :errorMessage,
            speedBytesPerSec = CASE WHEN :resetSpeed = 1 THEN 0 ELSE speedBytesPerSec END,
            etaSeconds = CASE WHEN :resetSpeed = 1 THEN -1 ELSE etaSeconds END,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateStatus(
        id: Long,
        status: DownloadStatus,
        statusDetail: String? = null,
        errorMessage: String? = null,
        resetSpeed: Boolean = true,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE downloads
        SET downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes,
            speedBytesPerSec = :speedBytesPerSec,
            etaSeconds = :etaSeconds,
            progressPercent = :progressPercent,
            statusDetail = :statusDetail,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateProgress(
        id: Long,
        downloadedBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long,
        etaSeconds: Long,
        progressPercent: Float,
        statusDetail: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE downloads
        SET status = :status,
            savePath = :savePath,
            publishedUri = :publishedUri,
            downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes,
            progressPercent = 100.0,
            speedBytesPerSec = 0,
            etaSeconds = 0,
            statusDetail = :statusDetail,
            errorMessage = NULL,
            completedAt = :completedAt,
            updatedAt = :completedAt
        WHERE id = :id
        """
    )
    suspend fun markCompleted(
        id: Long,
        savePath: String,
        publishedUri: String?,
        downloadedBytes: Long,
        totalBytes: Long,
        statusDetail: String? = "Completed",
        status: DownloadStatus = DownloadStatus.COMPLETED,
        completedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM downloads WHERE status = 'COMPLETED'")
    suspend fun clearCompleted()

    // Segment operations
    @Query("SELECT * FROM download_segments WHERE downloadId = :downloadId ORDER BY segmentIndex ASC")
    suspend fun getSegments(downloadId: Long): List<SegmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSegments(segments: List<SegmentEntity>)

    @Query(
        """
        UPDATE download_segments
        SET downloadedBytes = :downloadedBytes, status = :status
        WHERE downloadId = :downloadId AND segmentIndex = :segmentIndex
        """
    )
    suspend fun updateSegmentProgress(
        downloadId: Long,
        segmentIndex: Int,
        downloadedBytes: Long,
        status: SegmentStatus
    )

    @Query("DELETE FROM download_segments WHERE downloadId = :downloadId")
    suspend fun deleteSegments(downloadId: Long)
}

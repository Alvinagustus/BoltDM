package com.boltdm.app.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.documentfile.provider.DocumentFile
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import com.boltdm.app.data.model.DownloadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class LocalMediaFolder(
    val treeUri: String,
    val displayName: String,
    val videoCount: Int = 0,
    val audioCount: Int = 0
)

/**
 * High-performance SAF media scanner and thumbnail loader:
 * - Uses direct DocumentsContract ContentResolver cursor projections (1 IPC call per directory
 *   instead of 8+ Binder IPC calls per file via DocumentFile).
 * - Decodes scaled 256px thumbnails (not full 4K/1080p frames) with a memory-bounded 8 MB LruCache
 *   and Semaphore(2) concurrency cap to prevent GC pressure and scroll jank.
 */
class LocalMediaRepository(private val context: Context) {

    private val videoExts = setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "wmv", "m4v", "3gp", "ts", "mpg", "mpeg")
    private val audioExts = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr")

    // Memory-bounded 8 MB bitmap cache (sized in KB)
    private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    // Limit concurrent native MediaMetadataRetriever decodes to keep UI buttery smooth
    private val thumbSemaphore = Semaphore(2)

    private val docProjection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    suspend fun scanFolders(treeUris: Set<String>): Triple<List<LocalMediaFolder>, List<DownloadEntity>, List<DownloadEntity>> =
        withContext(Dispatchers.IO) {
            val folders = mutableListOf<LocalMediaFolder>()
            val videos = mutableListOf<DownloadEntity>()
            val audios = mutableListOf<DownloadEntity>()

            for (rawUri in treeUris) {
                val treeUri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: continue
                val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: continue
                val folderName = resolveFolderDisplayName(treeUri, rootDocId)
                var vCount = 0
                var aCount = 0

                scanDirectoryCursor(
                    treeUri = treeUri,
                    rawTreeUri = rawUri,
                    parentDocId = rootDocId,
                    folderName = folderName,
                    depth = 0,
                    maxDepth = 3
                ) { entity, isVideo ->
                    if (isVideo) {
                        videos += entity
                        vCount++
                    } else {
                        audios += entity
                        aCount++
                    }
                }

                folders += LocalMediaFolder(
                    treeUri = rawUri,
                    displayName = folderName,
                    videoCount = vCount,
                    audioCount = aCount
                )
            }

            Triple(
                folders,
                videos.sortedByDescending { it.completedAt ?: 0L },
                audios.sortedBy { it.fileName.lowercase(Locale.US) }
            )
        }

    private fun resolveFolderDisplayName(treeUri: Uri, rootDocId: String): String {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val queried = runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: rootDocId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Folder" }
    }

    private fun scanDirectoryCursor(
        treeUri: Uri,
        rawTreeUri: String,
        parentDocId: String,
        folderName: String,
        depth: Int,
        maxDepth: Int,
        onMediaFound: (DownloadEntity, Boolean) -> Unit
    ) {
        if (depth > maxDepth) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val subDirs = mutableListOf<String>()

        runCatching {
            context.contentResolver.query(childrenUri, docProjection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    if (docId.isNullOrBlank() || name.isNullOrBlank() || name.startsWith(".")) continue

                    val mimeRaw = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    if (mimeRaw == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < maxDepth) subDirs += docId
                        continue
                    }

                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val mime = mimeRaw?.lowercase(Locale.US).orEmpty()
                    val isVideo = ext in videoExts || mime.startsWith("video/")
                    val isAudio = !isVideo && (ext in audioExts || mime.startsWith("audio/"))
                    if (!isVideo && !isAudio) continue

                    val sizeBytes = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val lastModified = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val docUriStr = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString()
                    val syntheticId = -((docUriStr.hashCode().toLong() and 0x7FFFFFFFL) + 10_000L)

                    val entity = DownloadEntity(
                        id = syntheticId,
                        url = docUriStr,
                        fileName = name,
                        savePath = folderName,
                        publishedUri = docUriStr,
                        mimeType = mimeRaw,
                        category = if (isVideo) DownloadCategory.VIDEO else DownloadCategory.AUDIO,
                        sourceType = DownloadSourceType.DIRECT,
                        status = DownloadStatus.COMPLETED,
                        totalBytes = sizeBytes,
                        downloadedBytes = sizeBytes,
                        progressPercent = 100f,
                        statusDetail = folderName,
                        referer = rawTreeUri,
                        createdAt = lastModified,
                        completedAt = lastModified
                    )
                    onMediaFound(entity, isVideo)
                }
            }
        }

        for (childDirId in subDirs) {
            scanDirectoryCursor(
                treeUri = treeUri,
                rawTreeUri = rawTreeUri,
                parentDocId = childDirId,
                folderName = folderName,
                depth = depth + 1,
                maxDepth = maxDepth,
                onMediaFound = onMediaFound
            )
        }
    }

    fun getCachedThumbnail(entity: DownloadEntity): Bitmap? {
        val key = entity.publishedUri ?: entity.savePath
        return thumbCache.get(key)
    }

    suspend fun loadVideoThumbnail(entity: DownloadEntity): Bitmap? {
        val key = entity.publishedUri ?: entity.savePath
        thumbCache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            thumbSemaphore.withPermit {
                thumbCache.get(key)?.let { return@withPermit it }
                val retriever = MediaMetadataRetriever()
                try {
                    if (!entity.publishedUri.isNullOrBlank()) {
                        retriever.setDataSource(context, Uri.parse(entity.publishedUri))
                    } else {
                        val file = File(entity.savePath)
                        if (!file.exists()) return@withPermit null
                        retriever.setDataSource(file.absolutePath)
                    }
                    val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            1_000_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            256,
                            256
                        ) ?: retriever.getScaledFrameAtTime(
                            0L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            256,
                            256
                        )
                    } else {
                        val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: retriever.frameAtTime
                        raw?.let { downscaleBitmap(it, 256) }
                    }
                    if (frame != null) {
                        thumbCache.put(key, frame)
                    }
                    frame
                } catch (_: Exception) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
            }
        }
    }

    private fun downscaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val scaled = Bitmap.createScaledBitmap(
            src,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== src) src.recycle()
        return scaled
    }

    suspend fun deleteLocalFile(entity: DownloadEntity): Boolean = withContext(Dispatchers.IO) {
        val rawUri = entity.publishedUri
        if (!rawUri.isNullOrBlank()) {
            val uri = Uri.parse(rawUri)
            val docDeleted = runCatching {
                DocumentFile.fromSingleUri(context, uri)?.delete() == true
            }.getOrDefault(false)
            if (docDeleted) return@withContext true

            val resolverDeleted = runCatching {
                context.contentResolver.delete(uri, null, null) > 0
            }.getOrDefault(false)
            if (resolverDeleted) return@withContext true
        }
        runCatching {
            val f = File(entity.savePath)
            f.exists() && f.delete()
        }.getOrDefault(false)
    }
}

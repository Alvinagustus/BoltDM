package com.boltdm.app.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.documentfile.provider.DocumentFile
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import com.boltdm.app.data.model.DownloadStatus
import kotlinx.coroutines.Dispatchers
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
 * Scans user-selected device folders (via Android Storage Access Framework) for videos and music,
 * and caches real video frame thumbnails asynchronously for smooth scrolling.
 */
class LocalMediaRepository(private val context: Context) {

    private val videoExts = setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "wmv", "m4v", "3gp", "ts", "mpg", "mpeg")
    private val audioExts = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr")

    private val thumbCache = object : LruCache<String, Bitmap>(48) {}

    suspend fun scanFolders(treeUris: Set<String>): Triple<List<LocalMediaFolder>, List<DownloadEntity>, List<DownloadEntity>> =
        withContext(Dispatchers.IO) {
            val folders = mutableListOf<LocalMediaFolder>()
            val videos = mutableListOf<DownloadEntity>()
            val audios = mutableListOf<DownloadEntity>()

            for (rawUri in treeUris) {
                val uri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: continue
                val root = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull() ?: continue
                if (!root.exists() || !root.isDirectory) continue

                val folderName = root.name ?: uri.lastPathSegment?.substringAfterLast(':') ?: "Folder"
                var vCount = 0
                var aCount = 0

                collectFilesRecursive(root, depth = 0, maxDepth = 3) { doc ->
                    val name = doc.name ?: return@collectFilesRecursive
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val mime = doc.type?.lowercase(Locale.US).orEmpty()
                    val isVideo = ext in videoExts || mime.startsWith("video/")
                    val isAudio = !isVideo && (ext in audioExts || mime.startsWith("audio/"))
                    if (!isVideo && !isAudio) return@collectFilesRecursive

                    val docUriStr = doc.uri.toString()
                    val syntheticId = -((docUriStr.hashCode().toLong() and 0x7FFFFFFFL) + 10_000L)
                    val entity = DownloadEntity(
                        id = syntheticId,
                        url = docUriStr,
                        fileName = name,
                        savePath = folderName,
                        publishedUri = docUriStr,
                        mimeType = doc.type,
                        category = if (isVideo) DownloadCategory.VIDEO else DownloadCategory.AUDIO,
                        sourceType = DownloadSourceType.DIRECT,
                        status = DownloadStatus.COMPLETED,
                        totalBytes = doc.length(),
                        downloadedBytes = doc.length(),
                        progressPercent = 100f,
                        statusDetail = folderName,
                        referer = rawUri,
                        createdAt = doc.lastModified(),
                        completedAt = doc.lastModified()
                    )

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

    private fun collectFilesRecursive(
        dir: DocumentFile,
        depth: Int,
        maxDepth: Int,
        onFile: (DocumentFile) -> Unit
    ) {
        if (depth > maxDepth) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (child.isDirectory) {
                if (child.name?.startsWith(".") != true) {
                    collectFilesRecursive(child, depth + 1, maxDepth, onFile)
                }
            } else if (child.isFile) {
                onFile(child)
            }
        }
    }

    suspend fun loadVideoThumbnail(entity: DownloadEntity): Bitmap? {
        val key = entity.publishedUri ?: entity.savePath
        thumbCache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                if (!entity.publishedUri.isNullOrBlank()) {
                    retriever.setDataSource(context, Uri.parse(entity.publishedUri))
                } else {
                    val file = File(entity.savePath)
                    if (!file.exists()) return@withContext null
                    retriever.setDataSource(file.absolutePath)
                }
                val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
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

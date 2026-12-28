package com.boltdm.app.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.boltdm.app.data.model.DownloadCategory
import java.io.File
import java.io.IOException

data class PublishedFile(
    val displayPath: String,
    val contentUri: String?
)

/**
 * Publishes completed downloads into the user's public Downloads/BoltDM/<Category> folder
 * using MediaStore.Downloads on Android 10+ (Scoped Storage) or direct file copy on Android 8-9.
 */
object FilePublisher {

    fun publishToDownloads(
        context: Context,
        sourceFile: File,
        fileName: String,
        category: DownloadCategory,
        mimeType: String?
    ): PublishedFile {
        val resolvedMime = mimeType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
            ?: guessMimeFromName(fileName)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishViaMediaStore(context, sourceFile, fileName, category, resolvedMime)
        } else {
            publishLegacy(sourceFile, fileName, category)
        }
    }

    private fun publishViaMediaStore(
        context: Context,
        sourceFile: File,
        fileName: String,
        category: DownloadCategory,
        mimeType: String
    ): PublishedFile {
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/BoltDM/${category.folderName}"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Failed to create MediaStore entry for $fileName")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: throw IOException("Unable to open MediaStore output stream")

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            // Remove internal staging copy after publishing
            sourceFile.delete()

            return PublishedFile(
                displayPath = "$relativePath/$fileName",
                contentUri = uri.toString()
            )
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun publishLegacy(
        sourceFile: File,
        fileName: String,
        category: DownloadCategory
    ): PublishedFile {
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val targetDir = File(downloadsDir, "BoltDM/${category.folderName}").apply { mkdirs() }
        val targetFile = uniqueFile(targetDir, fileName)

        if (!sourceFile.renameTo(targetFile)) {
            sourceFile.copyTo(targetFile, overwrite = true)
            sourceFile.delete()
        }
        return PublishedFile(
            displayPath = targetFile.absolutePath,
            contentUri = null
        )
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val base = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        var counter = 1
        while (candidate.exists()) {
            val nextName = if (ext.isNotEmpty()) "${base}_($counter).$ext" else "${base}_($counter)"
            candidate = File(dir, nextName)
            counter++
        }
        return candidate
    }

    private fun guessMimeFromName(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}

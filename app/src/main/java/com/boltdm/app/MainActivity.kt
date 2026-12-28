package com.boltdm.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.engine.UrlClassifier
import com.boltdm.app.ui.BoltDmScreen
import com.boltdm.app.ui.DownloadViewModel
import com.boltdm.app.ui.theme.BoltDmTheme
import java.io.File

class MainActivity : ComponentActivity() {

    private val viewModel: DownloadViewModel by viewModels {
        val app = application as BoltDmApp
        DownloadViewModel.Factory(
            app.downloadManager,
            app.settingsRepository,
            app.localMediaRepository
        )
    }

    private val incomingSharedUrl = mutableStateOf<String?>(null)
    private val isInPipModeState = mutableStateOf(false)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permission result handled gracefully */ }

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.addPickedFolder(treeUri.toString())
            Toast.makeText(this, "Folder added to Library", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        handleIncomingIntent(intent)

        val playbackController = (application as BoltDmApp).playbackController

        setContent {
            BoltDmTheme {
                BoltDmScreen(
                    viewModel = viewModel,
                    playbackController = playbackController,
                    isInPipMode = isInPipModeState.value,
                    incomingSharedUrl = incomingSharedUrl.value,
                    onConsumedSharedUrl = { incomingSharedUrl.value = null },
                    onPickFolder = { folderPickerLauncher.launch(null) },
                    onEnterPipNow = ::enterVideoPipMode,
                    onShareFile = ::shareDownloadedFile,
                    onOpenExternalFile = ::openDownloadedFile
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val controller = (application as BoltDmApp).playbackController
        val pState = controller.state.value
        if (pState.isVideo && pState.isVideoFullscreenOpen && pState.isPlaying) {
            if (pState.pipEnabled) {
                enterVideoPipMode()
            } else {
                // User chose NOT to use PiP: immediately pause video when pressing Home
                controller.pauseIfPlaying()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        val controller = (application as BoltDmApp).playbackController
        val pState = controller.state.value
        // Always ensure video pauses in background unless actively in Picture-in-Picture mode
        if (pState.isVideo && !isInPictureInPictureMode) {
            controller.pauseIfPlaying()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState.value = isInPictureInPictureMode
    }

    private fun enterVideoPipMode() {
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        runCatching {
            enterPictureInPictureMode(params)
        }.onFailure {
            Toast.makeText(this, "Picture-in-Picture is not supported on this device", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            inspectClipboard()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val candidate = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        val extracted = UrlClassifier.extractUrlFromText(candidate)
        if (!extracted.isNullOrBlank()) {
            incomingSharedUrl.value = extracted
        }
    }

    private fun inspectClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount > 0) {
            val text = clip.getItemAt(0).coerceToText(this)?.toString()
            viewModel.onClipboardTextDetected(text)
        }
    }

    private fun resolveSharableUri(download: DownloadEntity): Uri? {
        return when {
            !download.publishedUri.isNullOrBlank() -> Uri.parse(download.publishedUri)
            else -> {
                val file = File(download.savePath)
                if (file.exists()) {
                    FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                } else {
                    null
                }
            }
        }
    }

    private fun shareDownloadedFile(download: DownloadEntity) {
        val uri = resolveSharableUri(download)
        if (uri == null) {
            Toast.makeText(this, "File not found on storage", Toast.LENGTH_SHORT).show()
            return
        }
        val mime = download.mimeType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() } ?: "*/*"
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(shareIntent, "Share ${download.fileName}"))
        }
    }

    private fun openDownloadedFile(download: DownloadEntity) {
        val uri = resolveSharableUri(download)
        if (uri == null) {
            Toast.makeText(this, "File saved at ${download.savePath}", Toast.LENGTH_LONG).show()
            return
        }

        val mime = download.mimeType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() } ?: "*/*"
        val openIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        runCatching {
            startActivity(Intent.createChooser(openIntent, "Open ${download.fileName}"))
        }.onFailure {
            Toast.makeText(this, "No app found to open ${download.fileName}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

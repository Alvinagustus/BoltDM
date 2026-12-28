package com.boltdm.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import com.boltdm.app.BoltDmApp
import com.boltdm.app.MainActivity
import com.boltdm.app.R
import com.boltdm.app.player.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground MediaPlayback service that attaches a Media3 MediaSession to the shared ExoPlayer
 * and displays lock-screen + notification shade controls (Prev / Play-Pause / Next / Close).
 */
class MusicPlaybackService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        val controller = (application as BoltDmApp).playbackController
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaSession.Builder(this, controller.exoPlayer)
            .setId("boltdm_music_session")
            .setSessionActivity(openAppIntent)
            .build()

        startInForeground(buildMediaNotification(controller.state.value))

        serviceScope.launch {
            controller.state.collectLatest { state ->
                if (state.currentItem == null || state.isVideo) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildMediaNotification(state))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = (application as BoltDmApp).playbackController
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> controller.togglePlayPause()
            ACTION_NEXT -> controller.next()
            ACTION_PREV -> controller.previous()
            ACTION_STOP -> {
                controller.stopAndClear()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildMediaNotification(state: PlaybackState): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevIntent = serviceActionIntent(ACTION_PREV, 10)
        val playPauseIntent = serviceActionIntent(ACTION_PLAY_PAUSE, 11)
        val nextIntent = serviceActionIntent(ACTION_NEXT, 12)
        val stopIntent = serviceActionIntent(ACTION_STOP, 13)

        val meta = state.currentMetadata
        val title = meta?.title
            ?: state.currentItem?.fileName?.substringBeforeLast('.')?.ifBlank { "Now Playing" }
            ?: "Now Playing"
        val subtitle = meta?.let { m ->
            if (!m.album.isNullOrBlank()) "${m.artist} · ${m.album}" else "${m.artist} · ${m.qualityBadge}"
        } ?: state.currentItem?.fileName?.substringAfterLast('.', "Audio")?.uppercase() ?: "BoltDM Audio"

        val builder = NotificationCompat.Builder(this, CHANNEL_MUSIC)
            .setSmallIcon(R.drawable.ic_launcher)
            .setLargeIcon(meta?.artwork)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openAppIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(state.isPlaying)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_previous, "Previous", prevIntent)
            .addAction(
                if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (state.isPlaying) "Pause" else "Play",
                playPauseIntent
            )
            .addAction(android.R.drawable.ic_media_next, "Next", nextIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close", stopIntent)

        mediaSession?.let { session ->
            builder.setStyle(
                MediaStyleNotificationHelper.MediaStyle(session)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }

        return builder.build()
    }

    private fun serviceActionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MusicPlaybackService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    override fun onDestroy() {
        serviceScope.cancel()
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_MUSIC = "boltdm_music_playback"
        private const val NOTIFICATION_ID = 2002
        private const val ACTION_PREV = "com.boltdm.app.MUSIC_PREV"
        private const val ACTION_PLAY_PAUSE = "com.boltdm.app.MUSIC_PLAY_PAUSE"
        private const val ACTION_NEXT = "com.boltdm.app.MUSIC_NEXT"
        private const val ACTION_STOP = "com.boltdm.app.MUSIC_STOP"

        fun start(context: Context) {
            ensureChannel(context)
            val intent = Intent(context, MusicPlaybackService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, MusicPlaybackService::class.java))
            }
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_MUSIC,
                "Music Player Controls",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Lock screen and notification bar music controls"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }
}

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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.boltdm.app.BoltDmApp
import com.boltdm.app.MainActivity
import com.boltdm.app.R
import com.boltdm.app.data.db.DownloadEntity
import com.boltdm.app.engine.UrlClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        startInForeground(buildNotification(emptyList()))
        observeDownloads()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                (application as BoltDmApp).downloadManager.pauseAll()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun observeDownloads() {
        val dao = (application as BoltDmApp).database.downloadDao()
        serviceScope.launch {
            dao.observeAll().collectLatest { all ->
                val active = all.filter { it.status.isActive }
                if (active.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(FOREGROUND_NOTIFICATION_ID, buildNotification(active))
                }
            }
        }
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(active: List<DownloadEntity>): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseAllIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val totalSpeed = active.sumOf { it.speedBytesPerSec }
        val avgProgress = if (active.isNotEmpty()) {
            active.map { it.progressPercent }.average().toInt().coerceIn(0, 100)
        } else {
            0
        }

        val title = when (active.size) {
            0 -> "BoltDM Ready"
            1 -> active.first().fileName
            else -> "Downloading ${active.size} files"
        }

        val subtitle = when {
            active.isEmpty() -> "Preparing download queue…"
            totalSpeed > 0L -> "${avgProgress}% • ${UrlClassifier.formatSpeed(totalSpeed)}"
            else -> active.first().statusDetail ?: "Working…"
        }

        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, avgProgress, active.isEmpty() || avgProgress == 0)
            .addAction(0, "Pause All", pauseAllIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_PROGRESS = "boltdm_progress"
        const val CHANNEL_EVENTS = "boltdm_events"
        private const val FOREGROUND_NOTIFICATION_ID = 1001
        private const val ACTION_PAUSE_ALL = "com.boltdm.app.ACTION_PAUSE_ALL"

        fun start(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS,
                "Active Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Live progress and speed for active downloads"
            }

            val eventsChannel = NotificationChannel(
                CHANNEL_EVENTS,
                "Download Completed / Alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications when downloads finish or fail"
            }

            nm.createNotificationChannel(progressChannel)
            nm.createNotificationChannel(eventsChannel)
        }

        fun notifyCompleted(context: Context, fileName: String, savedPath: String) {
            ensureChannels(context)
            val openAppIntent = PendingIntent.getActivity(
                context,
                fileName.hashCode(),
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_EVENTS)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Download complete")
                .setContentText("$fileName • $savedPath")
                .setAutoCancel(true)
                .setContentIntent(openAppIntent)
                .build()

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify((fileName.hashCode() and 0x7FFFFFFF) + 2000, notification)
        }

        fun notifyFailed(context: Context, fileName: String, reason: String?) {
            ensureChannels(context)
            val notification = NotificationCompat.Builder(context, CHANNEL_EVENTS)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Download failed: $fileName")
                .setContentText(reason ?: "Tap to retry in BoltDM")
                .setAutoCancel(true)
                .build()

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify((fileName.hashCode() and 0x7FFFFFFF) + 3000, notification)
        }
    }
}

package com.boltdm.app

import android.app.Application
import com.boltdm.app.data.LocalMediaRepository
import com.boltdm.app.data.SettingsRepository
import com.boltdm.app.data.db.AppDatabase
import com.boltdm.app.player.MediaPlaybackController
import com.boltdm.app.service.DownloadForegroundService
import com.boltdm.app.service.DownloadManager

class BoltDmApp : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var localMediaRepository: LocalMediaRepository
        private set

    lateinit var downloadManager: DownloadManager
        private set

    lateinit var playbackController: MediaPlaybackController
        private set

    override fun onCreate() {
        super.onCreate()
        DownloadForegroundService.ensureChannels(this)
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        localMediaRepository = LocalMediaRepository(this)
        downloadManager = DownloadManager(
            context = this,
            dao = database.downloadDao(),
            settingsRepository = settingsRepository
        )
        playbackController = MediaPlaybackController(this)
    }
}

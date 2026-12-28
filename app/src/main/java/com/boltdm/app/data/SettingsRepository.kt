package com.boltdm.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.boltdm.app.data.model.UserSettings
import com.boltdm.app.data.model.VideoQualityPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "boltdm_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val DEFAULT_THREADS = intPreferencesKey("default_threads")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val CLIPBOARD_MONITOR = booleanPreferencesKey("clipboard_monitor")
        val DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        val PICKED_FOLDERS = stringSetPreferencesKey("picked_folders")
    }

    val settingsFlow: Flow<UserSettings> = context.settingsDataStore.data.map { prefs ->
        UserSettings(
            defaultThreads = (prefs[Keys.DEFAULT_THREADS] ?: 8).coerceIn(1, 16),
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT] ?: 3).coerceIn(1, 5),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            clipboardMonitorEnabled = prefs[Keys.CLIPBOARD_MONITOR] ?: true,
            defaultQuality = prefs[Keys.DEFAULT_QUALITY]
                ?.let { runCatching { VideoQualityPreset.valueOf(it) }.getOrNull() }
                ?: VideoQualityPreset.BEST
        )
    }

    val pickedFoldersFlow: Flow<Set<String>> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.PICKED_FOLDERS] ?: emptySet()
    }

    suspend fun current(): UserSettings = settingsFlow.first()

    suspend fun addPickedFolder(treeUri: String) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.PICKED_FOLDERS] ?: emptySet()
            prefs[Keys.PICKED_FOLDERS] = current + treeUri
        }
    }

    suspend fun removePickedFolder(treeUri: String) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.PICKED_FOLDERS] ?: emptySet()
            prefs[Keys.PICKED_FOLDERS] = current - treeUri
        }
    }

    suspend fun updateDefaultThreads(threads: Int) {
        context.settingsDataStore.edit { it[Keys.DEFAULT_THREADS] = threads.coerceIn(1, 16) }
    }

    suspend fun updateMaxConcurrent(count: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 5) }
    }

    suspend fun updateWifiOnly(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun updateClipboardMonitor(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.CLIPBOARD_MONITOR] = enabled }
    }

    suspend fun updateDefaultQuality(preset: VideoQualityPreset) {
        context.settingsDataStore.edit { it[Keys.DEFAULT_QUALITY] = preset.name }
    }
}

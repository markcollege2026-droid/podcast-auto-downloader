package com.example.podcastfetcher.data.repo

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** All user preferences, backed by a single Preferences DataStore file. */
data class AppSettings(
    val checkIntervalMinutes: Int = DEFAULT_INTERVAL_MINUTES,
    val wifiOnly: Boolean = false,
    val onlyWhileCharging: Boolean = false,
    val autoDownload: Boolean = false,
    val autoDeleteAfterShare: Boolean = false,
    val notificationsPromptShown: Boolean = false,
) {
    companion object {
        const val DEFAULT_INTERVAL_MINUTES = 60

        /** Intervals offered in Settings, in minutes. 15 is the WorkManager periodic minimum. */
        val INTERVAL_OPTIONS = listOf(15, 30, 60, 180, 360, 720, 1440)
    }
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val CHECK_INTERVAL = longPreferencesKey("check_interval_minutes")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val CHARGING_ONLY = booleanPreferencesKey("only_while_charging")
        val AUTO_DOWNLOAD = booleanPreferencesKey("auto_download")
        val AUTO_DELETE_AFTER_SHARE = booleanPreferencesKey("auto_delete_after_share")
        val NOTIFICATIONS_PROMPT_SHOWN = booleanPreferencesKey("notifications_prompt_shown")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            checkIntervalMinutes = (prefs[Keys.CHECK_INTERVAL] ?: AppSettings.DEFAULT_INTERVAL_MINUTES.toLong())
                .toInt()
                .let { stored -> AppSettings.INTERVAL_OPTIONS.firstOrNull { it == stored } ?: AppSettings.DEFAULT_INTERVAL_MINUTES },
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            onlyWhileCharging = prefs[Keys.CHARGING_ONLY] ?: false,
            autoDownload = prefs[Keys.AUTO_DOWNLOAD] ?: false,
            autoDeleteAfterShare = prefs[Keys.AUTO_DELETE_AFTER_SHARE] ?: false,
            notificationsPromptShown = prefs[Keys.NOTIFICATIONS_PROMPT_SHOWN] ?: false,
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setCheckIntervalMinutes(minutes: Int) {
        val safe = AppSettings.INTERVAL_OPTIONS.firstOrNull { it == minutes }
            ?: AppSettings.DEFAULT_INTERVAL_MINUTES
        context.dataStore.edit { it[Keys.CHECK_INTERVAL] = safe.toLong() }
    }

    suspend fun setWifiOnly(enabled: Boolean) = context.dataStore.edit { it[Keys.WIFI_ONLY] = enabled }

    suspend fun setOnlyWhileCharging(enabled: Boolean) =
        context.dataStore.edit { it[Keys.CHARGING_ONLY] = enabled }

    suspend fun setAutoDownload(enabled: Boolean) =
        context.dataStore.edit { it[Keys.AUTO_DOWNLOAD] = enabled }

    suspend fun setAutoDeleteAfterShare(enabled: Boolean) =
        context.dataStore.edit { it[Keys.AUTO_DELETE_AFTER_SHARE] = enabled }

    suspend fun setNotificationsPromptShown(shown: Boolean) =
        context.dataStore.edit { it[Keys.NOTIFICATIONS_PROMPT_SHOWN] = shown }
}

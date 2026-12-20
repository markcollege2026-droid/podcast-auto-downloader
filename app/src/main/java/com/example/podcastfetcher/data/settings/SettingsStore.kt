package com.example.podcastfetcher.data.settings

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.podcastfetcher.domain.model.AppSettings
import com.example.podcastfetcher.domain.model.CheckInterval
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/** DataStore (Preferences) backed settings for the single supported feed. */
class SettingsStore(private val context: Context) {

    private object Keys {
        val FEED_URL = stringPreferencesKey("feed_url")
        val INTERVAL_MINUTES = longPreferencesKey("interval_minutes")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val CHARGING_ONLY = booleanPreferencesKey("charging_only")
        val PODCAST_TITLE = stringPreferencesKey("podcast_title")
        val ETAG = stringPreferencesKey("etag")
        val LAST_MODIFIED = stringPreferencesKey("last_modified")
        val LAST_CHECK_MILLIS = longPreferencesKey("last_check_millis")
        val LAST_ERROR = stringPreferencesKey("last_error")
        val FIRST_RUN_DONE = booleanPreferencesKey("first_run_done")
    }

    private val store get() = context.settingsDataStore

    val settings: Flow<AppSettings> = store.data.map { it.toSettings() }

    suspend fun current(): AppSettings = settings.first()

    /** Saves the form values. Changing the URL resets validators and the first-run state. */
    suspend fun updateConfig(feedUrl: String, intervalMinutes: Long, wifiOnly: Boolean, chargingOnly: Boolean) {
        store.edit { p ->
            val urlChanged = p[Keys.FEED_URL] != feedUrl
            p[Keys.FEED_URL] = feedUrl
            p[Keys.INTERVAL_MINUTES] = intervalMinutes
            p[Keys.WIFI_ONLY] = wifiOnly
            p[Keys.CHARGING_ONLY] = chargingOnly
            if (urlChanged) {
                p.remove(Keys.ETAG)
                p.remove(Keys.LAST_MODIFIED)
                p.remove(Keys.PODCAST_TITLE)
                p[Keys.FIRST_RUN_DONE] = false
            }
        }
    }

    suspend fun updateFeedMetadata(title: String?, etag: String?, lastModified: String?) {
        store.edit { p ->
            if (!title.isNullOrBlank()) p[Keys.PODCAST_TITLE] = title.trim()
            p.putOrRemove(Keys.ETAG, etag)
            p.putOrRemove(Keys.LAST_MODIFIED, lastModified)
        }
    }

    suspend fun updateCheck(atMillis: Long, error: String?) {
        store.edit { p ->
            p[Keys.LAST_CHECK_MILLIS] = atMillis
            p.putOrRemove(Keys.LAST_ERROR, error)
        }
    }

    suspend fun setFirstRunDone() {
        store.edit { it[Keys.FIRST_RUN_DONE] = true }
    }

    private fun <T> MutablePreferences.putOrRemove(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else set(key, value)
    }

    private fun Preferences.toSettings() = AppSettings(
        feedUrl = this[Keys.FEED_URL] ?: "",
        intervalMinutes = this[Keys.INTERVAL_MINUTES] ?: CheckInterval.H1.minutes,
        wifiOnly = this[Keys.WIFI_ONLY] ?: true,
        chargingOnly = this[Keys.CHARGING_ONLY] ?: false,
        podcastTitle = this[Keys.PODCAST_TITLE],
        etag = this[Keys.ETAG],
        lastModified = this[Keys.LAST_MODIFIED],
        lastCheckMillis = this[Keys.LAST_CHECK_MILLIS],
        lastError = this[Keys.LAST_ERROR],
        firstRunDone = this[Keys.FIRST_RUN_DONE] ?: false,
    )
}

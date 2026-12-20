package com.example.podcastfetcher.domain

import com.example.podcastfetcher.domain.model.AppSettings
import com.example.podcastfetcher.domain.model.Episode
import com.example.podcastfetcher.domain.model.FeedFetchResult
import com.example.podcastfetcher.domain.model.FeedItem
import kotlinx.coroutines.flow.Flow

/** Everything the domain needs from persistence and the network. Implemented in the data layer. */
interface PodcastRepository {
    // Settings and feed bookkeeping
    fun observeSettings(): Flow<AppSettings>
    suspend fun settings(): AppSettings
    suspend fun saveConfig(feedUrl: String, intervalMinutes: Long, wifiOnly: Boolean, chargingOnly: Boolean)
    suspend fun saveFeedMetadata(title: String?, etag: String?, lastModified: String?)
    suspend fun recordCheck(atMillis: Long, error: String?)
    suspend fun markFirstRunDone()
    suspend fun fetchFeed(settings: AppSettings): FeedFetchResult

    // Episodes
    fun observeEpisodes(): Flow<List<Episode>>
    fun observePendingCount(): Flow<Int>
    suspend fun episode(guid: String): Episode?
    suspend fun knownGuids(): Set<String>
    suspend fun insertDiscovered(items: List<FeedItem>, pendingFirstRun: Boolean, atMillis: Long)
    suspend fun pendingEpisodes(): List<Episode>
    suspend fun clearPendingFlags()
    suspend fun setDownloading(guid: String)
    suspend fun setDownloaded(guid: String, fileUri: String, fileName: String, atMillis: Long)
    suspend fun setRetryable(guid: String, message: String)
    suspend fun setFailed(guid: String, message: String)
    suspend fun clearFile(guid: String)
}

/** Enqueues background work. Implemented with WorkManager in the work layer. */
interface WorkQueue {
    suspend fun enqueueDownload(guid: String, replace: Boolean)
    fun requestCheckNow()
}

/** Deletes a previously published episode file. */
interface EpisodeFileStore {
    fun delete(uri: String): Boolean
}

/** Input validation for the feed URL text field. */
object FeedUrlValidator {
    /** Returns a user-facing error, or null when the URL is acceptable. */
    fun validate(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return "Enter the feed URL"
        val scheme = text.substringBefore(':', "").lowercase()
        if (scheme != "http" && scheme != "https") return "URL must start with http:// or https://"
        val host = text.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.isBlank() || host.any { it.isWhitespace() }) return "URL has no valid host name"
        return null
    }

    fun normalize(raw: String): String = raw.trim()
}


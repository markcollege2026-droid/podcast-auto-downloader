package com.example.podcastfetcher.data.repository

import com.example.podcastfetcher.data.db.EpisodeDao
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.network.FeedClient
import com.example.podcastfetcher.data.settings.SettingsStore
import com.example.podcastfetcher.domain.PodcastRepository
import com.example.podcastfetcher.domain.model.AppSettings
import com.example.podcastfetcher.domain.model.Episode
import com.example.podcastfetcher.domain.model.EpisodeStatus
import com.example.podcastfetcher.domain.model.FeedFetchResult
import com.example.podcastfetcher.domain.model.FeedItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.IOException

/** Combines DataStore settings, the Room episodes table and the feed client. */
class RoomPodcastRepository(
    private val settingsStore: SettingsStore,
    private val dao: EpisodeDao,
    private val feedClient: FeedClient,
) : PodcastRepository {

    override fun observeSettings(): Flow<AppSettings> = settingsStore.settings

    override suspend fun settings(): AppSettings = settingsStore.current()

    override suspend fun saveConfig(feedUrl: String, intervalMinutes: Long, wifiOnly: Boolean, chargingOnly: Boolean) =
        settingsStore.updateConfig(feedUrl, intervalMinutes, wifiOnly, chargingOnly)

    override suspend fun saveFeedMetadata(title: String?, etag: String?, lastModified: String?) =
        settingsStore.updateFeedMetadata(title, etag, lastModified)

    override suspend fun recordCheck(atMillis: Long, error: String?) =
        settingsStore.updateCheck(atMillis, error)

    override suspend fun markFirstRunDone() = settingsStore.setFirstRunDone()

    override suspend fun fetchFeed(settings: AppSettings): FeedFetchResult = try {
        feedClient.fetch(settings.feedUrl, settings.etag, settings.lastModified)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        FeedFetchResult.Failed("Network error: ${e.message ?: e.javaClass.simpleName}", retryable = true)
    } catch (e: Exception) {
        FeedFetchResult.Failed("Could not read feed: ${e.message ?: e.javaClass.simpleName}", retryable = false)
    }

    override fun observeEpisodes(): Flow<List<Episode>> =
        dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observePendingCount(): Flow<Int> = dao.observePendingCount()

    override suspend fun episode(guid: String): Episode? = dao.get(guid)?.toDomain()

    override suspend fun knownGuids(): Set<String> = dao.allGuids().toSet()

    override suspend fun insertDiscovered(items: List<FeedItem>, pendingFirstRun: Boolean, atMillis: Long) {
        if (items.isEmpty()) return
        dao.insertIgnore(items.map { it.toEntity(pendingFirstRun, atMillis) })
    }

    override suspend fun pendingEpisodes(): List<Episode> = dao.pending().map { it.toDomain() }

    override suspend fun clearPendingFlags() = dao.clearPending()

    override suspend fun setDownloading(guid: String) =
        dao.setStatus(guid, EpisodeStatus.DOWNLOADING.name, null)

    override suspend fun setDownloaded(guid: String, fileUri: String, fileName: String, atMillis: Long) =
        dao.markDownloaded(guid, fileUri, fileName, atMillis)

    override suspend fun setRetryable(guid: String, message: String) =
        dao.setStatus(guid, EpisodeStatus.DISCOVERED.name, message)

    override suspend fun setFailed(guid: String, message: String) =
        dao.setStatus(guid, EpisodeStatus.FAILED.name, message)

    override suspend fun clearFile(guid: String) = dao.clearFile(guid)

    private fun FeedItem.toEntity(pending: Boolean, atMillis: Long) = EpisodeEntity(
        guid = guid,
        title = title,
        link = link,
        pubDateMillis = pubDateMillis,
        enclosureUrl = enclosureUrl,
        enclosureType = enclosureType,
        enclosureLength = enclosureLength,
        status = EpisodeStatus.DISCOVERED.name,
        pendingFirstRun = pending,
        discoveredAtMillis = atMillis,
        fileUri = null,
        fileName = null,
        errorMessage = null,
        downloadedAtMillis = null,
    )

    private fun EpisodeEntity.toDomain() = Episode(
        guid = guid,
        title = title,
        pubDateMillis = pubDateMillis,
        enclosureUrl = enclosureUrl,
        enclosureType = enclosureType,
        status = runCatching { EpisodeStatus.valueOf(status) }.getOrDefault(EpisodeStatus.DISCOVERED),
        pendingFirstRun = pendingFirstRun,
        fileUri = fileUri,
        fileName = fileName,
        errorMessage = errorMessage,
    )
}

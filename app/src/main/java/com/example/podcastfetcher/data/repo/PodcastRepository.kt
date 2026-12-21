package com.example.podcastfetcher.data.repo

import com.example.podcastfetcher.data.api.FeedFetchResult
import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.db.EpisodeDao
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.db.PodcastDao
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.parser.MimeTypes
import com.example.podcastfetcher.domain.ClassifiedEpisode
import com.example.podcastfetcher.domain.EpisodeClassifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Outcome of subscribing to a feed URL. */
sealed interface SubscribeResult {
    data class Success(val podcast: PodcastEntity, val baselineCount: Int) : SubscribeResult
    data class AlreadySubscribed(val podcast: PodcastEntity) : SubscribeResult
    data class Failure(val message: String) : SubscribeResult
}

/** Outcome of checking one podcast for new episodes. */
data class CheckOutcome(
    val podcastId: Long,
    val podcastTitle: String,
    /** Newly discovered episodes (status NEW) in feed order. */
    val newEpisodes: List<EpisodeEntity>,
    /** True when the request returned 304 or simply had nothing new. */
    val notModified: Boolean,
    val error: String? = null,
    /** True when the feed had to be downloaded because the server ignored our validators. */
    val didFullFetch: Boolean = false,
)

/**
 * Single source of truth for podcasts and episodes. Used by the UI layer, WorkManager workers
 * and the notification receiver alike.
 */
open class PodcastRepository(
    private val podcastDao: PodcastDao,
    private val episodeDao: EpisodeDao,
    private val feedFetcher: FeedFetcher,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /**
     * Runs a block inside one database transaction. The app passes Room's withTransaction so the
     * podcast row and its baseline episodes are committed together; tests can leave the default.
     */
    private val transaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) {

    open val podcasts: Flow<List<PodcastEntity>> = podcastDao.observeAll()

    fun podcast(id: Long): Flow<PodcastEntity?> = podcastDao.observeById(id)

    suspend fun podcastOnce(id: Long): PodcastEntity? = podcastDao.getById(id)

    suspend fun allPodcasts(): List<PodcastEntity> = podcastDao.getAll()

    /**
     * Subscribes to [feedUrl]: fetches the feed once, stores the podcast and records every
     * existing episode as IGNORED_OLD so the Inbox only ever contains later releases.
     */
    open suspend fun subscribe(
        feedUrl: String,
        titleHint: String? = null,
        authorHint: String? = null,
        artworkHint: String? = null,
    ): SubscribeResult = withContext(Dispatchers.IO) {
        val url = feedUrl.trim()
        if (!isHttpUrl(url)) {
            return@withContext SubscribeResult.Failure("Enter a valid http:// or https:// RSS feed URL")
        }
        try {
            subscribeInternal(url, titleHint, authorHint, artworkHint)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The contract is a SubscribeResult, never an exception: the UI restores its busy
            // state from the result, so a throw would leave the Subscribe button disabled.
            SubscribeResult.Failure(
                e.message?.takeIf { it.isNotBlank() } ?: "Could not save the subscription",
            )
        }
    }

    private suspend fun subscribeInternal(
        url: String,
        titleHint: String?,
        authorHint: String?,
        artworkHint: String?,
    ): SubscribeResult {
        val existing = podcastDao.getByFeedUrl(url)
        if (existing != null) return SubscribeResult.AlreadySubscribed(existing)

        return when (val result = feedFetcher.fetch(url)) {
            is FeedFetchResult.Failure -> SubscribeResult.Failure(result.message)
            FeedFetchResult.NotModified -> SubscribeResult.Failure("The feed server returned an unexpected 304")
            is FeedFetchResult.Success -> {
                val feed = result.feed
                val now = clock()
                val podcast = PodcastEntity(
                    title = feed.title?.takeIf { it.isNotBlank() }
                        ?: titleHint?.takeIf { it.isNotBlank() }
                        ?: url.substringAfterLast('/').substringBefore('?').ifBlank { "Podcast" },
                    author = feed.author?.takeIf { it.isNotBlank() } ?: authorHint,
                    artworkUrl = feed.artworkUrl?.takeIf { it.isNotBlank() } ?: artworkHint,
                    feedUrl = url,
                    etag = result.etag,
                    lastModified = result.lastModified,
                    subscribedAt = now,
                    lastCheckedAt = now,
                    lastError = null,
                )
                val baseline = EpisodeClassifier.baseline(feed)
                try {
                    // One transaction: a background check must never observe the podcast row
                    // before its baseline exists, or it would insert the whole back catalogue
                    // (undated items in particular) as NEW and put old episodes in the Inbox.
                    var result: SubscribeResult? = null
                    transaction {
                        val podcastId = podcastDao.insert(podcast)
                        val stored = podcast.copy(id = podcastId)
                        insertClassified(stored, baseline, now)
                        result = SubscribeResult.Success(stored, baseline.size)
                    }
                    result ?: SubscribeResult.Failure("Could not save the subscription")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Unique index on feedUrl: a concurrent subscribe won the race. The
                    // transaction rolled back, so nothing was half-written.
                    podcastDao.getByFeedUrl(url)?.let { return SubscribeResult.AlreadySubscribed(it) }
                    return SubscribeResult.Failure("Could not save the subscription: ${e.message}")
                }
            }
        }
    }

    /** True for an absolute http(s) URL with no whitespace; anything else is rejected up front. */
    private fun isHttpUrl(value: String): Boolean =
        value.isNotEmpty() &&
            !value.any { it.isWhitespace() } &&
            (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)) &&
            value.substringAfter("://").isNotBlank()

    suspend fun unsubscribe(podcastId: Long) {
        podcastDao.deleteById(podcastId) // episodes cascade
    }

    /**
     * Checks one podcast for new episodes using conditional headers.
     * New episodes are inserted with status NEW; nothing else becomes visible in the Inbox.
     * Never throws: failures are recorded on the podcast row and reported in the outcome.
     */
    suspend fun checkPodcast(podcastId: Long): CheckOutcome? = withContext(Dispatchers.IO) {
        val podcast = podcastDao.getById(podcastId) ?: return@withContext null
        val now = clock()
        when (
            val result = feedFetcher.fetch(
                feedUrl = podcast.feedUrl,
                etag = podcast.etag,
                lastModified = podcast.lastModified,
            )
        ) {
            is FeedFetchResult.Failure -> {
                podcastDao.updateCheckError(podcast.id, now, result.message)
                CheckOutcome(
                    podcastId = podcast.id,
                    podcastTitle = podcast.title,
                    newEpisodes = emptyList(),
                    notModified = false,
                    error = result.message,
                )
            }

            FeedFetchResult.NotModified -> {
                podcastDao.updateCheckState(podcast.id, podcast.etag, podcast.lastModified, now)
                CheckOutcome(
                    podcastId = podcast.id,
                    podcastTitle = podcast.title,
                    newEpisodes = emptyList(),
                    notModified = true,
                )
            }

            is FeedFetchResult.Success -> {
                val feed = result.feed
                val known = episodeDao.getGuidsForPodcast(podcast.id).toSet()
                val classified = EpisodeClassifier.classifyNewEpisodes(feed, known, podcast.subscribedAt)
                val inserted = insertClassified(podcast, classified, now)
                podcastDao.updateCheckState(podcast.id, result.etag, result.lastModified, now)
                // Refresh stored metadata if the feed now provides better values.
                val newTitle = podcast.title.ifBlank { feed.title.orEmpty() }
                val newAuthor = podcast.author ?: feed.author
                val newArt = podcast.artworkUrl ?: feed.artworkUrl
                if (newTitle != podcast.title || newAuthor != podcast.author || newArt != podcast.artworkUrl) {
                    podcastDao.updateMetadata(podcast.id, newTitle, newAuthor, newArt, now)
                }
                val newEpisodes = inserted
                    .filter { it.status == EpisodeStatus.NEW }
                    .sortedByDescending { it.pubDate ?: it.discoveredAt }
                CheckOutcome(
                    podcastId = podcast.id,
                    podcastTitle = newTitle.ifBlank { podcast.title },
                    newEpisodes = newEpisodes,
                    notModified = false,
                    didFullFetch = true,
                )
            }
        }
    }

    /** Checks every subscribed podcast in turn. */
    suspend fun checkAllPodcasts(): List<CheckOutcome> =
        allPodcasts().mapNotNull { podcast -> checkPodcast(podcast.id) }

    private suspend fun insertClassified(
        podcast: PodcastEntity,
        classified: List<ClassifiedEpisode>,
        now: Long,
    ): List<EpisodeEntity> {
        val entities = classified.mapNotNull { item ->
            val episode = item.episode
            val hasAudio = episode.audioUrl != null
            val status = if (item.status == EpisodeStatus.NEW && !hasAudio) {
                // An episode with no playable enclosure cannot be downloaded: never put it in
                // the Inbox, but remember its GUID so it is not re-examined forever.
                EpisodeStatus.IGNORED_OLD
            } else {
                item.status
            }
            if (episode.title.isBlank() && !hasAudio) return@mapNotNull null
            EpisodeEntity(
                podcastId = podcast.id,
                guid = episode.guid,
                title = episode.title.ifBlank { "Untitled episode" },
                description = episode.description,
                pubDate = episode.pubDate,
                audioUrl = episode.audioUrl,
                mimeType = MimeTypes.sanitize(episode.mimeType, episode.audioUrl),
                sizeBytes = episode.sizeBytes,
                durationSec = episode.durationSec,
                status = status,
                discoveredAt = now,
                artworkUrl = episode.artworkUrl,
                link = episode.link,
            )
        }
        val ids = episodeDao.insertAll(entities)
        return entities.mapIndexedNotNull { index, entity ->
            val id = ids.getOrNull(index) ?: return@mapIndexedNotNull null
            if (id == -1L) null else entity.copy(id = id)
        }
    }
}

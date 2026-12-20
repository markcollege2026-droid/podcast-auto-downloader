package com.example.podcastfetcher.domain

import com.example.podcastfetcher.domain.model.FeedFetchResult

sealed interface CheckResult {
    /** HTTP 304: nothing changed on the server. */
    data object NotModified : CheckResult

    /** The feed was fetched and parsed. [queued] episodes were handed to the download queue. */
    data class Checked(val newEpisodes: Int, val queued: Int) : CheckResult

    data class Failed(val message: String, val retryable: Boolean) : CheckResult
}

/**
 * Use case behind both the periodic check and "Check now":
 * fetch the feed conditionally, find unseen GUIDs, store them and queue downloads.
 *
 * Until the first-run question is answered, new episodes are stored as pending and
 * nothing is downloaded automatically.
 */
class CheckForNewEpisodes(
    private val repository: PodcastRepository,
    private val work: WorkQueue,
) {
    suspend operator fun invoke(): CheckResult {
        val now = System.currentTimeMillis()
        val settings = repository.settings()
        if (settings.feedUrl.isBlank()) {
            return CheckResult.Failed("No feed URL configured", retryable = false)
        }

        return when (val fetched = repository.fetchFeed(settings)) {
            is FeedFetchResult.NotModified -> {
                repository.recordCheck(now, error = null)
                CheckResult.NotModified
            }

            is FeedFetchResult.Failed -> {
                repository.recordCheck(now, error = fetched.message)
                CheckResult.Failed(fetched.message, fetched.retryable)
            }

            is FeedFetchResult.Fetched -> {
                repository.saveFeedMetadata(fetched.feed.title, fetched.etag, fetched.lastModified)
                val newItems = NewEpisodeDetector.findNew(fetched.feed.items, repository.knownGuids())
                val pending = !settings.firstRunDone
                repository.insertDiscovered(newItems, pendingFirstRun = pending, atMillis = now)
                if (!pending) {
                    newItems.forEach { work.enqueueDownload(it.guid, replace = false) }
                }
                repository.recordCheck(now, error = null)
                CheckResult.Checked(
                    newEpisodes = newItems.size,
                    queued = if (pending) 0 else newItems.size,
                )
            }
        }
    }
}

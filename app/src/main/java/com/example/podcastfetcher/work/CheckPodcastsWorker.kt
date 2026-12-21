package com.example.podcastfetcher.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.core.NewEpisodeNotifier
import com.example.podcastfetcher.core.Notifications
import com.example.podcastfetcher.data.repo.CheckOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Checks every subscribed podcast for new episodes.
 *
 * One periodic request (unique name, KEEP policy) is scheduled by [CheckScheduler]; "Check now"
 * enqueues a one-time request of this same worker.
 *
 * Behaviour per podcast:
 *  - a conditional GET is made (ETag / Last-Modified); 304 means "no change" and costs nothing
 *  - new GUIDs found after subscribing are stored as NEW and notified
 *  - if the "auto-download" setting is on, each new episode is queued for download immediately
 *
 * Any failure is recorded on the podcast row and reported as retry so WorkManager applies its
 * exponential backoff. The worker never throws.
 */
class CheckPodcastsWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as? PodcastFetcherApp)?.container ?: return Result.success()
        val notifier = NewEpisodeNotifier(applicationContext)
        var hadFailure = false

        try {
            val settings = container.settingsRepository.current()
            val podcasts = container.podcastRepository.allPodcasts()
            if (podcasts.isEmpty()) return Result.success()

            for (podcast in podcasts) {
                val outcome = container.podcastRepository.checkPodcast(podcast.id)
                if (outcome == null) continue
                if (outcome.error != null) {
                    hadFailure = true
                    continue
                }
                if (outcome.newEpisodes.isEmpty()) continue

                // Notify. Artwork is fetched off the main thread; failure is fine.
                val artwork: Map<String, android.graphics.Bitmap?> = withContext(Dispatchers.IO) {
                    val url = podcast.artworkUrl
                    if (url.isNullOrBlank()) emptyMap() else mapOf(url to Notifications.fetchArtwork(url))
                }
                notifier.notifyNewEpisodes(podcast, outcome.newEpisodes, artwork)

                if (settings.autoDownload) {
                    outcome.newEpisodes.forEach { episode ->
                        DownloadEpisodeWorker.enqueueWithSettings(
                            context = applicationContext,
                            episodeId = episode.id,
                            settings = settings,
                        )
                    }
                }
            }
        } catch (e: Exception) {
            // Record nothing here (per-podcast errors are already stored); ask WorkManager to
            // retry with backoff.
            return Result.retry()
        }

        return if (hadFailure) Result.retry() else Result.success()
    }

    companion object {
        /** Name of the unique periodic work request. */
        const val PERIODIC_WORK_NAME = "check_podcasts_periodic"
        /** Name of the one-time "Check now" request. */
        const val ONE_TIME_WORK_NAME = "check_podcasts_now"
    }
}

/** Small helper used by the UI and tests to decide whether a check found anything. */
internal fun CheckOutcome.hasSomethingNew(): Boolean = newEpisodes.isNotEmpty()

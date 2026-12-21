package com.example.podcastfetcher.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.core.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles the notification action buttons without opening the app.
 *
 * "Download" enqueues the episode's download work directly from the notification;
 * "Dismiss" marks the episode DISMISSED and cancels its notification.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val episodeId = intent.getLongExtra(EXTRA_EPISODE_ID, -1L)
        if (episodeId <= 0) return

        val container = (context.applicationContext as? PodcastFetcherApp)?.container ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_DOWNLOAD -> {
                        // An explicit tap on "Download" always starts right away: the
                        // "Only while charging" setting only delays automatic downloads.
                        container.episodeRepository.markDownloading(episodeId)
                        DownloadEpisodeWorker.enqueue(context.applicationContext, episodeId)
                    }
                    ACTION_DISMISS -> {
                        container.episodeRepository.dismiss(episodeId)
                    }
                }
                // The notification is not useful any more either way.
                Notifications.cancel(context, Notifications.newEpisodeId(episodeId))
                // Keep the group summary in sync (or remove it when the last child is gone).
                container.refreshGroupSummary()
            } catch (e: Exception) {
                // A receiver must never crash the process.
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_DOWNLOAD = "com.example.podcastfetcher.action.DOWNLOAD_EPISODE"
        const val ACTION_DISMISS = "com.example.podcastfetcher.action.DISMISS_EPISODE"
        const val EXTRA_EPISODE_ID = "episode_id"
        const val EXTRA_PODCAST_ID = "podcast_id"

        fun intent(context: Context, action: String, episodeId: Long, podcastId: Long): Intent =
            Intent(context, NotificationActionReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_EPISODE_ID, episodeId)
                putExtra(EXTRA_PODCAST_ID, podcastId)
            }
    }
}

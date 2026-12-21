package com.example.podcastfetcher.core

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.podcastfetcher.R
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.work.NotificationActionReceiver
import java.text.DateFormat
import java.util.Date

/**
 * Builds the "new episode" notifications: one per episode with Download / Dismiss actions,
 * grouped under a single summary when a check finds several at once.
 */
class NewEpisodeNotifier(private val context: Context) {

    /**
     * Posts one notification per episode plus a group summary.
     *
     * @param artwork optional map of artwork URL -> bitmap, fetched off the main thread by the
     *   caller (workers). Missing artwork simply means no large icon.
     */
    fun notifyNewEpisodes(
        podcast: PodcastEntity,
        episodes: List<EpisodeEntity>,
        artwork: Map<String, Bitmap?> = emptyMap(),
    ) {
        if (episodes.isEmpty()) return
        if (!Notifications.canPostNotifications(context)) return
        Notifications.ensureChannels(context)

        val manager = NotificationManagerCompat.from(context)
        episodes.forEach { episode ->
            val notification = buildEpisodeNotification(podcast, episode, artwork[podcast.artworkUrl])
            try {
                manager.notify(Notifications.newEpisodeId(episode.id), notification)
            } catch (e: SecurityException) {
                return
            }
        }

        if (episodes.size > 1) {
            val summary = NotificationCompat.Builder(context, Notifications.CHANNEL_NEW_EPISODES)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("${episodes.size} new episodes")
                .setContentText(episodes.take(3).joinToString(" · ") { it.title })
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        episodes.joinToString("\n") { "• ${it.title}" },
                    ),
                )
                .setGroup(GROUP_KEY)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setContentIntent(bodyIntent(null))
                .setAutoCancel(true)
                .build()
            try {
                manager.notify(Notifications.SUMMARY_ID, summary)
            } catch (e: SecurityException) {
                // ignore
            }
        }
    }

    private fun buildEpisodeNotification(
        podcast: PodcastEntity,
        episode: EpisodeEntity,
        artwork: Bitmap?,
    ): Notification {
        val title = episode.title
        val text = podcast.title + formatDate(episode.pubDate)

        val bodyIntent = bodyIntent(episode.id)
        val downloadIntent = actionIntent(
            episodeId = episode.id,
            podcastId = podcast.id,
            action = NotificationActionReceiver.ACTION_DOWNLOAD,
            requestCode = episode.id.toInt(),
        )
        val dismissIntent = actionIntent(
            episodeId = episode.id,
            podcastId = podcast.id,
            action = NotificationActionReceiver.ACTION_DISMISS,
            requestCode = (episode.id + 500_000).toInt(),
        )

        val builder = NotificationCompat.Builder(context, Notifications.CHANNEL_NEW_EPISODES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(podcast.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setWhen(episode.pubDate ?: episode.discoveredAt)
            .setShowWhen(true)
            .setGroup(GROUP_KEY)
            .setContentIntent(bodyIntent)
            .setAutoCancel(true)
            .addAction(
                R.drawable.ic_notification,
                "Download",
                downloadIntent,
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Dismiss",
                dismissIntent,
            )
        if (artwork != null) {
            builder.setLargeIcon(artwork)
        }
        return builder.build()
    }

    private fun actionIntent(
        episodeId: Long,
        podcastId: Long,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = NotificationActionReceiver.intent(context, action, episodeId, podcastId)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun bodyIntent(episodeId: Long?): PendingIntent {
        val requestCode = episodeId?.let { 1_000_000 + (it % 100_000).toInt() } ?: 999_999
        return Notifications.immutableActivityIntent(
            context,
            Notifications.openInboxIntent(context, episodeId),
            requestCode,
        )
    }

    private fun formatDate(epochMillis: Long?): String {
        if (epochMillis == null) return ""
        val formatted = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(epochMillis))
        return " · $formatted"
    }

    companion object {
        const val GROUP_KEY = "com.example.podcastfetcher.NEW_EPISODES"
    }
}

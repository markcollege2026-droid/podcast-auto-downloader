package com.example.podcastfetcher.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.podcastfetcher.R
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Central place for notification channels, ids and builder defaults.
 *
 * Two channels are created: "New episodes" (default importance) and "Downloads" (low importance,
 * because download progress is not urgent).
 */
object Notifications {

    const val CHANNEL_NEW_EPISODES = "new_episodes"
    const val CHANNEL_DOWNLOADS = "downloads"

    /** Notification id of the "N new episodes" group summary. */
    const val SUMMARY_ID = 9000
    /** Base id for per-episode "new episode" notifications. */
    private const val NEW_EPISODE_ID_BASE = 10_000
    /**
     * Base id for per-episode download progress notifications.
     *
     * Starts at 200_000 so the download range [200_000, 299_999] can never overlap the new
     * episode range [10_000, 109_999]: with two 100_000-wide ranges starting 10_000 apart,
     * episode N's new-episode notification used to replace episode (N-10_000)'s progress
     * notification (and vice versa) once the database held ids 10_000 apart.
     */
    private const val DOWNLOAD_ID_BASE = 200_000

    private val artworkCache = ConcurrentHashMap<String, Bitmap?>()

    fun newEpisodeId(episodeId: Long): Int = NEW_EPISODE_ID_BASE + (episodeId % 100_000).toInt()

    fun downloadId(episodeId: Long): Int = DOWNLOAD_ID_BASE + (episodeId % 100_000).toInt()

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val newEpisodes = NotificationChannel(
            CHANNEL_NEW_EPISODES,
            context.getString(R.string.channel_new_episodes),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.channel_new_episodes_desc)
            setShowBadge(true)
        }
        val downloads = NotificationChannel(
            CHANNEL_DOWNLOADS,
            context.getString(R.string.channel_downloads),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.channel_downloads_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(newEpisodes)
        manager.createNotificationChannel(downloads)
    }

    /** True when POST_NOTIFICATIONS is granted (always true below API 33). */
    fun canPostNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    /** Launch mode that reuses a running task instead of stacking activities. */
    fun openInboxIntent(context: Context, episodeId: Long? = null): Intent =
        Intent(context, com.example.podcastfetcher.MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (episodeId != null) putExtra(EXTRA_EPISODE_ID, episodeId)
        }

    const val EXTRA_EPISODE_ID = "com.example.podcastfetcher.extra.EPISODE_ID"
    const val EXTRA_PODCAST_ID = "com.example.podcastfetcher.extra.PODCAST_ID"

    /**
     * Immutable PendingIntent that opens [intent]. Requires BUNDLE_API 23+, so it is immutable
     * everywhere it is used (the mutable one is only created for the share chooser callback).
     */
    fun immutableActivityIntent(context: Context, intent: Intent, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * Downloads [url] into a small bitmap for a notification large icon. Runs on a background
     * thread and returns null on any failure: artwork is a nice-to-have, never a hard requirement.
     */
    fun fetchArtwork(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        artworkCache[url]?.let { return it }
        return try {
            val connection = URL(url).openConnection()
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            val bytes = connection.getInputStream().use { it.readBytes() }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            artworkCache[url] = bitmap
            bitmap
        } catch (e: Exception) {
            artworkCache[url] = null
            null
        }
    }

    fun builder(context: Context, channelId: String): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(false)
            .setOnlyAlertOnce(false)

    fun cancel(context: Context, id: Int) {
        NotificationManagerCompat.from(context).cancel(id)
    }

    fun notifyIfAllowed(context: Context, id: Int, notification: android.app.Notification) {
        if (!canPostNotifications(context)) return
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the call: nothing to do.
        }
    }
}

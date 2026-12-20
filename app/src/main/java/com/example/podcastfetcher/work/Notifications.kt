package com.example.podcastfetcher.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo

/** Notification channels and builders. Uses system icons only, so there are no binary assets. */
object Notifications {
    const val CHANNEL_NEW_EPISODES = "new_episodes"
    const val CHANNEL_DOWNLOAD_PROGRESS = "download_progress"

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_NEW_EPISODES,
                "New episodes",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = "Shown when a new episode finished downloading" },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_DOWNLOAD_PROGRESS,
                "Download progress",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "Progress of episode downloads" },
        )
    }

    /** Foreground notification required by expedited / long-running download work. */
    fun foregroundInfo(context: Context, guid: String, title: String, percent: Int?): ForegroundInfo {
        val notification = progressNotification(context, title, percent)
        val id = WorkNames.notificationId(guid)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun updateProgress(context: Context, guid: String, title: String, percent: Int?) {
        if (!canPost(context)) return
        NotificationManagerCompat.from(context)
            .notify(WorkNames.notificationId(guid), progressNotification(context, title, percent))
    }

    @SuppressLint("MissingPermission")
    fun notifyDownloaded(context: Context, guid: String, title: String) {
        val manager = NotificationManagerCompat.from(context)
        manager.cancel(WorkNames.notificationId(guid))
        if (!canPost(context)) return
        val notification = NotificationCompat.Builder(context, CHANNEL_NEW_EPISODES)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("New episode downloaded: $title")
            .setContentText("Saved to Downloads")
            .setAutoCancel(true)
            .build()
        manager.notify(WorkNames.notificationId(guid) + 1, notification)
    }

    fun canPost(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun progressNotification(context: Context, title: String, percent: Int?): Notification =
        NotificationCompat.Builder(context, CHANNEL_DOWNLOAD_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading episode")
            .setContentText(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, percent ?: 0, percent == null)
            .build()
}

package com.example.podcastfetcher.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.podcastfetcher.data.repo.AppSettings
import java.util.concurrent.TimeUnit

/** Owns the WorkManager schedule: one periodic check + on-demand "Check now". */
object CheckScheduler {

    /**
     * Schedules the unique periodic check. Uses KEEP so re-scheduling on every app start does
     * not reset the interval and starve the user of checks.
     */
    fun schedulePeriodic(context: Context, settings: AppSettings) {
        val intervalMinutes = settings.checkIntervalMinutes.coerceAtLeast(15).toLong()
        val request = PeriodicWorkRequestBuilder<CheckPodcastsWorker>(intervalMinutes, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG_CHECK)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            CheckPodcastsWorker.PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /**
     * Replaces the periodic request with new settings (interval or Wi-Fi-only changed).
     * UPDATE keeps the existing schedule when only the interval changed; if the constraints
     * need to change we cancel and re-enqueue so the new Wi-Fi-only flag takes effect.
     */
    fun reschedule(context: Context, settings: AppSettings) {
        WorkManager.getInstance(context).cancelUniqueWork(CheckPodcastsWorker.PERIODIC_WORK_NAME)
        schedulePeriodic(context, settings)
    }

    /** Enqueues an immediate one-time check ("Check now"). */
    fun checkNow(context: Context, wifiOnly: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<CheckPodcastsWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG_CHECK)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            CheckPodcastsWorker.ONE_TIME_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    const val TAG_CHECK = "check_podcasts"
}

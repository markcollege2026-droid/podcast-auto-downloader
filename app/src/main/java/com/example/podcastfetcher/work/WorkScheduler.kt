package com.example.podcastfetcher.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.example.podcastfetcher.data.settings.SettingsStore
import com.example.podcastfetcher.domain.WorkQueue
import com.example.podcastfetcher.domain.model.AppSettings
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Owns all WorkManager enqueueing.
 * - Periodic check: unique work, KEEP on app start (re-enqueues if missing after reboot or
 *   process death), UPDATE when settings change so the new interval and constraints apply.
 * - Manual check: one-time unique work, REPLACE.
 * - Downloads: one unique one-time work per episode GUID, expedited, with settings constraints.
 */
class WorkScheduler(
    private val context: Context,
    private val settings: SettingsStore,
) : WorkQueue {

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    /** Called on app start. Keeps an existing schedule; creates one if it is missing. */
    fun ensurePeriodicCheck(settings: AppSettings) {
        workManager.enqueueUniquePeriodicWork(
            WorkNames.PERIODIC_CHECK,
            ExistingPeriodicWorkPolicy.KEEP,
            periodicRequest(settings),
        )
    }

    /** Called when settings are saved. Replaces the schedule so interval and constraints update. */
    fun reschedulePeriodicCheck(settings: AppSettings) {
        workManager.enqueueUniquePeriodicWork(
            WorkNames.PERIODIC_CHECK,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodicRequest(settings),
        )
    }

    /** Next scheduled periodic run, or null when no periodic work is enqueued. */
    suspend fun nextPeriodicCheckMillis(): Long? {
        val infos: List<WorkInfo> = workManager.getWorkInfosForUniqueWork(WorkNames.PERIODIC_CHECK).await()
        return infos
            .firstOrNull { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
            ?.nextScheduleTimeMillis
            ?.takeIf { it != Long.MAX_VALUE }
    }

    override fun requestCheckNow() {
        val request = OneTimeWorkRequestBuilder<CheckFeedWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(WorkNames.MANUAL_CHECK, ExistingWorkPolicy.REPLACE, request)
    }

    override suspend fun enqueueDownload(guid: String, replace: Boolean) {
        val current = settings.current()
        val request = OneTimeWorkRequestBuilder<DownloadEpisodeWorker>()
            .setInputData(workDataOf(DownloadEpisodeWorker.KEY_GUID to guid))
            .setConstraints(networkConstraints(current.wifiOnly, current.chargingOnly))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(WorkNames.DOWNLOAD_TAG)
            .build()
        workManager.enqueueUniqueWork(
            WorkNames.download(guid),
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun periodicRequest(settings: AppSettings) =
        PeriodicWorkRequestBuilder<CheckFeedWorker>(settings.intervalMinutes, TimeUnit.MINUTES)
            .setConstraints(networkConstraints(settings.wifiOnly, settings.chargingOnly))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

    private fun networkConstraints(wifiOnly: Boolean, chargingOnly: Boolean): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(chargingOnly)
            .build()

    private companion object {
        const val BACKOFF_SECONDS = 30L
    }
}

object WorkNames {
    const val PERIODIC_CHECK = "feed-periodic-check"
    const val MANUAL_CHECK = "feed-manual-check"
    const val DOWNLOAD_TAG = "episode-download"

    fun download(guid: String): String = "download-${sha1(guid)}"

    /** Stable notification id per episode. */
    fun notificationId(guid: String): Int = sha1(guid).take(7).toInt(16)

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

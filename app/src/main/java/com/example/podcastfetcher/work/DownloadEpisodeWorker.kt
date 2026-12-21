package com.example.podcastfetcher.work

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.podcastfetcher.MainActivity
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.R
import com.example.podcastfetcher.core.DownloadException
import com.example.podcastfetcher.core.Notifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Downloads one episode's audio file.
 *
 * One unique OneTimeWork per episode (KEEP policy). Runs as expedited/foreground work with a
 * progress notification showing a percentage and a Cancel action, streams to a ".part" temp
 * file, resumes with an HTTP Range request if a partial file already exists, follows redirects
 * (OkHttp default) and renames the temp file into place when the transfer is verified.
 *
 * Status flow: NEW -> DOWNLOADING -> DOWNLOADED, or FAILED with the reason stored on the row.
 */
class DownloadEpisodeWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    /**
     * WorkManager asks for this before the worker starts when the work is expedited on API < 31
     * (and on other internal paths). Without an override [CoroutineWorker] throws
     * "Not implemented", so provide a valid placeholder that [doWork] immediately replaces with
     * the real episode title and progress.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo(
            episodeId = inputData.getLong(KEY_EPISODE_ID, 0L),
            title = applicationContext.getString(R.string.app_name),
            percent = 0,
            indeterminate = true,
        )

    override suspend fun doWork(): Result {
        val container = (applicationContext as? PodcastFetcherApp)?.container ?: return Result.failure()
        val episodeId = inputData.getLong(KEY_EPISODE_ID, -1L)
        if (episodeId <= 0) return Result.failure()

        val episode = container.episodeRepository.episodeOnce(episodeId) ?: return Result.failure()
        val podcast = container.episodeRepository.podcastFor(episode.podcastId)
        val audioUrl = episode.audioUrl?.takeIf { it.isNotBlank() } ?: run {
            container.episodeRepository.markFailed(episodeId, "This episode has no audio URL")
            return Result.success()
        }

        container.episodeRepository.markDownloading(episodeId)
        // Promoting to the foreground only buys a progress notification; if the system refuses
        // (Android 12+ background start restrictions, a revoked notification permission, a
        // missing service type on an OEM build, …) the transfer must still go ahead. The
        // system-side failure happens on the main thread inside WorkManager's
        // SystemForegroundService, which is why the service type is also declared in the
        // manifest; this guard covers the worker-side call.
        trySetForeground(episodeId, episode.title, 0, indeterminate = true)

        val storage = container.storage
        val finalFile = storage.targetFile(episode, podcast?.title)
        val tempFile = storage.tempFileFor(finalFile)

        // The download itself is blocking I/O; progress updates are suspend calls, so they are
        // funnelled through a flow and handled by a collecting coroutine on this worker.
        val progress = MutableSharedFlow<Pair<Long, Long>>(extraBufferCapacity = 128)
        val transfer: Throwable? = try {
            coroutineScope {
                val collector = launch {
                    progress.collect { (downloaded, total) ->
                        updateProgress(episodeId, episode.title, downloaded, total)
                    }
                }
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        container.downloader.download(
                            url = audioUrl,
                            tempFile = tempFile,
                            expectedBytes = episode.sizeBytes,
                            onProgress = { downloaded, total ->
                                progress.tryEmit(downloaded to total)
                            },
                            // Blocking socket reads ignore thread interruption, so the
                            // downloader polls the job instead: pressing Cancel stops the
                            // transfer instead of letting it run to the end.
                            isCancelled = { !isActive },
                        )
                        null
                    } catch (e: Exception) {
                        e
                    }
                }
                collector.cancel()
                outcome
            }
        } catch (e: CancellationException) {
            // The user pressed Cancel (or WorkManager stopped the job): keep the partial file
            // for a future resume and put the episode back in the Inbox so it can be retried.
            // The coroutine is already cancelled, so the DB write must be NonCancellable.
            withContext(NonCancellable) {
                container.episodeRepository.resetToNew(episodeId)
            }
            throw e
        }

        // If cancellation was observed without an exception escaping (the blocking transfer can
        // finish normally while the job is already cancelled), treat it as a cancel too — never
        // as a failure, and never leave the row stuck in DOWNLOADING.
        if (!currentCoroutineContext().isActive) {
            withContext(NonCancellable) {
                container.episodeRepository.resetToNew(episodeId)
            }
            throw CancellationException("Download cancelled")
        }

        if (transfer != null) {
            val message = (transfer as? DownloadException)?.message
                ?: transfer.message
                ?: "Download failed"
            container.episodeRepository.markFailed(episodeId, message)
            return finishWithError(episodeId, episode.title, message)
        }

        if (!tempFile.exists() || tempFile.length() == 0L) {
            val message = "The server returned no data"
            container.episodeRepository.markFailed(episodeId, message)
            return finishWithError(episodeId, episode.title, message)
        }
        if (finalFile.exists()) finalFile.delete()
        if (!tempFile.renameTo(finalFile)) {
            // Rename can fail across mount points; fall back to a copy.
            try {
                tempFile.inputStream().use { input ->
                    FileOutputStream(finalFile).use { output -> input.copyTo(output) }
                }
                tempFile.delete()
            } catch (e: IOException) {
                val message = "Could not save the file: ${e.message}"
                container.episodeRepository.markFailed(episodeId, message)
                return finishWithError(episodeId, episode.title, message)
            }
        }

        container.episodeRepository.markDownloaded(episodeId, finalFile.absolutePath)
        notifyDownloadFinished(episodeId, episode.title, podcast?.title)
        return Result.success()
    }

    private suspend fun updateProgress(episodeId: Long, title: String, downloaded: Long, total: Long) {
        val percent = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else -1
        setProgress(
            workDataOf(
                KEY_PROGRESS_BYTES to downloaded,
                KEY_PROGRESS_TOTAL to total,
                KEY_PROGRESS_PERCENT to percent,
            ),
        )
        trySetForeground(episodeId, title, percent, indeterminate = total <= 0)
    }

    /**
     * Promotes the work to the foreground, ignoring any refusal from the system.
     *
     * The progress notification is a nicety: background-start restrictions, a revoked
     * notification permission or a device without a matching foreground-service type must not
     * abort the transfer. Cancellation, however, must propagate so "Cancel" still stops the
     * download, so it is rethrown rather than swallowed.
     */
    private suspend fun trySetForeground(
        episodeId: Long,
        title: String,
        percent: Int,
        indeterminate: Boolean,
    ) {
        try {
            setForeground(createForegroundInfo(episodeId, title, percent, indeterminate))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Foreground promotion is best-effort; the download continues in the background.
        }
    }

    private fun finishWithError(episodeId: Long, title: String, message: String): Result {
        val notification = Notifications.builder(applicationContext, Notifications.CHANNEL_DOWNLOADS)
            .setContentTitle("Download failed: $title")
            .setContentText(message)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentIntent(
                Notifications.immutableActivityIntent(
                    applicationContext,
                    Notifications.openInboxIntent(applicationContext, episodeId),
                    episodeId.toInt() + 700_000,
                ),
            )
            .build()
        Notifications.notifyIfAllowed(applicationContext, Notifications.downloadId(episodeId), notification)
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    private fun notifyDownloadFinished(episodeId: Long, title: String, podcastTitle: String?) {
        val notification = Notifications.builder(applicationContext, Notifications.CHANNEL_DOWNLOADS)
            .setContentTitle("Downloaded: $title")
            .setContentText(podcastTitle ?: applicationContext.getString(R.string.app_name))
            .setOngoing(false)
            .setAutoCancel(true)
            .setProgress(0, 0, false)
            .setContentIntent(
                Notifications.immutableActivityIntent(
                    applicationContext,
                    Intent(applicationContext, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(Notifications.EXTRA_EPISODE_ID, episodeId)
                        putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_DOWNLOADED)
                    },
                    episodeId.toInt() + 800_000,
                ),
            )
            .build()
        Notifications.notifyIfAllowed(applicationContext, Notifications.downloadId(episodeId), notification)
    }

    private fun createForegroundInfo(
        episodeId: Long,
        title: String,
        percent: Int,
        indeterminate: Boolean,
    ): ForegroundInfo {
        Notifications.ensureChannels(applicationContext)
        val cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val builder = NotificationCompat.Builder(applicationContext, Notifications.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Downloading episode")
            .setContentText(if (percent >= 0) "$title · $percent%" else title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            .setContentIntent(
                Notifications.immutableActivityIntent(
                    applicationContext,
                    Notifications.openInboxIntent(applicationContext, episodeId),
                    episodeId.toInt() + 600_000,
                ),
            )
        if (indeterminate) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(100, percent, false)
        }
        val notification: Notification = builder.build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ForegroundInfo(Notifications.downloadId(episodeId), notification, FOREGROUND_SERVICE_TYPE)
        } else {
            ForegroundInfo(Notifications.downloadId(episodeId), notification)
        }
    }

    companion object {
        const val KEY_EPISODE_ID = "episode_id"
        const val KEY_PROGRESS_BYTES = "progress_bytes"
        const val KEY_PROGRESS_TOTAL = "progress_total"
        const val KEY_PROGRESS_PERCENT = "progress_percent"
        const val KEY_ERROR = "error"
        private const val FOREGROUND_SERVICE_TYPE = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        /** Unique work name for one episode's download; also used by startup recovery. */
        fun workName(episodeId: Long) = "download_episode_$episodeId"

        /**
         * Enqueues (or keeps) the unique download work for an episode.
         *
         * Expedited so it starts immediately even when the app is in the background (e.g. from a
         * notification action). When [requireCharging] is true (the "Only while charging"
         * setting) the request gets a charging constraint and therefore cannot be expedited —
         * WorkManager rejects expedited work with constraints other than network — so it simply
         * waits for the charger. Work may also require the network.
         */
        fun enqueue(
            context: Context,
            episodeId: Long,
            requireCharging: Boolean = false,
            requireUnmetered: Boolean = false,
        ) {
            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(
                    if (requireUnmetered) androidx.work.NetworkType.UNMETERED
                    else androidx.work.NetworkType.CONNECTED,
                )
                .apply { if (requireCharging) setRequiresCharging(true) }
                .build()
            val builder = OneTimeWorkRequestBuilder<DownloadEpisodeWorker>()
                .setInputData(Data.Builder().putLong(KEY_EPISODE_ID, episodeId).build())
                .addTag(TAG)
                .setConstraints(constraints)
                .setBackoffCriteria(
                    androidx.work.BackoffPolicy.EXPONENTIAL,
                    30,
                    java.util.concurrent.TimeUnit.SECONDS,
                )
            if (!requireCharging) {
                builder.setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context).enqueueUniqueWork(
                workName(episodeId),
                ExistingWorkPolicy.KEEP,
                builder.build(),
            )
        }

        /** Convenience overload that reads the charging/Wi-Fi settings before enqueueing. */
        fun enqueueWithSettings(
            context: Context,
            episodeId: Long,
            settings: com.example.podcastfetcher.data.repo.AppSettings,
        ) {
            enqueue(
                context = context,
                episodeId = episodeId,
                requireCharging = settings.onlyWhileCharging,
                requireUnmetered = settings.wifiOnly,
            )
        }

        fun cancel(context: Context, episodeId: Long) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(episodeId))
        }

        const val TAG = "download"
    }
}

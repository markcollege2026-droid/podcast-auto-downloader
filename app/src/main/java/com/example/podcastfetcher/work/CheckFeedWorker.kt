package com.example.podcastfetcher.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.podcastfetcher.PodcastApp
import com.example.podcastfetcher.domain.CheckResult

/** Periodic and manual feed check. Delegates all logic to the CheckForNewEpisodes use case. */
class CheckFeedWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as PodcastApp).container
        return when (val result = container.checkForNewEpisodes()) {
            is CheckResult.NotModified -> {
                Log.i(TAG, "Feed not modified")
                Result.success()
            }

            is CheckResult.Checked -> {
                Log.i(TAG, "Feed checked: ${result.newEpisodes} new, ${result.queued} queued")
                Result.success()
            }

            is CheckResult.Failed -> {
                Log.w(TAG, "Feed check failed: ${result.message}")
                if (result.retryable && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
            }
        }
    }

    private companion object {
        const val TAG = "CheckFeedWorker"
        const val MAX_ATTEMPTS = 5
    }
}

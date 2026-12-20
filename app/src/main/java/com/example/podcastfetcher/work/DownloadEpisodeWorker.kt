package com.example.podcastfetcher.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.workDataOf
import androidx.work.WorkerParameters
import com.example.podcastfetcher.PodcastApp
import com.example.podcastfetcher.domain.FileNames
import com.example.podcastfetcher.domain.model.EpisodeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Downloads one episode. Runs expedited with a foreground progress notification.
 * The partial file lives in the cache directory so a later attempt (or a new process)
 * resumes with an HTTP Range request.
 */
class DownloadEpisodeWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    private val container get() = (applicationContext as PodcastApp).container

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val guid = inputData.getString(KEY_GUID).orEmpty()
        val title = container.repository.episode(guid)?.title ?: "episode"
        return Notifications.foregroundInfo(applicationContext, guid, title, percent = null)
    }

    override suspend fun doWork(): Result {
        val guid = inputData.getString(KEY_GUID) ?: return Result.failure()
        val repo = container.repository
        val episode = repo.episode(guid) ?: return Result.failure()
        if (episode.status == EpisodeStatus.DOWNLOADED) return Result.success()

        val settings = repo.settings()
        val partial = partialFile(applicationContext, guid)
        val extension = FileNames.extensionFor(episode.enclosureUrl, episode.enclosureType)
        val fileName = FileNames.episodeFileName(episode.title, extension)
        val mimeType = episode.enclosureType?.takeIf { it.startsWith("audio/") }
            ?: FileNames.mimeTypeForExtension(extension)

        repo.setDownloading(guid)
        setForeground(getForegroundInfo())

        return try {
            var lastPercent = -1
            val file = container.downloader.download(episode.enclosureUrl, partial) { done, total ->
                val percent = total?.let { if (it > 0) (done * 100 / it).toInt() else null }
                if (percent != lastPercent) {
                    lastPercent = percent ?: lastPercent
                    Notifications.updateProgress(applicationContext, guid, episode.title, percent)
                    setProgressAsync(workDataOf(KEY_PROGRESS to (percent ?: 0)))
                }
            }

            val stored = container.storage.publish(
                source = file,
                podcastFolder = folderName(settings.podcastTitle),
                fileName = fileName,
                mimeType = mimeType,
            )
            repo.setDownloaded(guid, stored.uri, stored.displayName, System.currentTimeMillis())
            partial.delete()
            Notifications.notifyDownloaded(applicationContext, guid, episode.title)
            Log.i(TAG, "Downloaded ${stored.displayName}")
            Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { repo.setRetryable(guid, "Download was interrupted") }
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            Log.w(TAG, "Download failed for ${episode.title}: $message")
            val attempt = runAttemptCount + 1
            if (attempt < MAX_ATTEMPTS) {
                repo.setRetryable(guid, "Attempt $attempt failed: $message. Retrying.")
                Result.retry()
            } else {
                repo.setFailed(guid, message)
                Result.failure()
            }
        }
    }

    private fun folderName(podcastTitle: String?): String =
        FileNames.sanitize(podcastTitle?.takeIf { it.isNotBlank() } ?: "Podcast", maxLength = 80)

    companion object {
        const val KEY_GUID = "guid"
        const val KEY_PROGRESS = "progress"
        private const val TAG = "DownloadEpisodeWorker"
        private const val MAX_ATTEMPTS = 3

        fun partialFile(context: Context, guid: String): File {
            val name = MessageDigest.getInstance("SHA-1").digest(guid.toByteArray())
                .joinToString("") { "%02x".format(it) }
            return File(File(context.cacheDir, "partial"), "$name.part")
        }
    }
}

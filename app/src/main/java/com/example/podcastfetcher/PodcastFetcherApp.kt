package com.example.podcastfetcher

import android.app.Application
import androidx.work.Configuration
import com.example.podcastfetcher.core.Notifications
import com.example.podcastfetcher.work.CheckScheduler
import com.example.podcastfetcher.work.DownloadEpisodeWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Application entry point.
 *
 * WorkManager is initialised on demand through [Configuration.Provider] (the default
 * initializer is removed in the manifest). The notification channels and the periodic check
 * are set up here so they exist even if the app is started by a worker or a receiver.
 */
class PodcastFetcherApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) android.util.Log.INFO else android.util.Log.ERROR)
            .build()

    override fun onCreate() {
        super.onCreate()
        container = AppContainer.get(this)
        Notifications.ensureChannels(this)
        applicationScope.launch {
            runCatching {
                val settings = container.settingsRepository.settings.first()
                CheckScheduler.schedulePeriodic(applicationContext, settings)
                container.episodeRepository.cleanupOrphans()
                // An episode can be left DOWNLOADING when its work was cancelled and the
                // process died before the reset ran; put such rows back in the Inbox.
                container.episodeRepository.recoverInterruptedDownloads { episodeId ->
                    container.workManager
                        .getWorkInfosForUniqueWork(DownloadEpisodeWorker.workName(episodeId))
                        .get()
                        .any { !it.state.isFinished }
                }
            }
        }
    }
}

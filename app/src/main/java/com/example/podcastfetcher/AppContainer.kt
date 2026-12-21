package com.example.podcastfetcher

import android.content.Context
import androidx.room.withTransaction
import androidx.work.WorkManager
import com.example.podcastfetcher.core.EpisodeDownloader
import com.example.podcastfetcher.core.EpisodeStorage
import com.example.podcastfetcher.core.NewEpisodeNotifier
import com.example.podcastfetcher.core.Notifications
import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.api.FyydApi
import com.example.podcastfetcher.data.api.ITunesApi
import com.example.podcastfetcher.data.api.PodcastSearchEngine
import com.example.podcastfetcher.data.db.AppDatabase
import com.example.podcastfetcher.data.repo.EpisodeRepository
import com.example.podcastfetcher.data.repo.PodcastRepository
import com.example.podcastfetcher.data.repo.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Manual dependency container. Everything is created lazily and shared across the Activity,
 * Workers and BroadcastReceivers (they all reach it through [PodcastFetcherApp.container]).
 */
class AppContainer(private val context: Context) {

    private val httpClient: OkHttpClient by lazy { FeedFetcher.defaultClient() }

    val database: AppDatabase by lazy { AppDatabase.get(context) }

    val storage: EpisodeStorage by lazy { EpisodeStorage(context) }

    val settingsRepository: SettingsRepository by lazy { SettingsRepository(context) }

    val feedFetcher: FeedFetcher by lazy { FeedFetcher(httpClient) }

    val iTunesApi: ITunesApi by lazy { ITunesApi(httpClient) }

    val fyydApi: FyydApi by lazy { FyydApi(httpClient) }

    /**
     * Search runs against Apple's directory and the open fyyd directory (as Tempo does);
     * see [PodcastSearchEngine] for the merge rules.
     */
    val searchEngine: PodcastSearchEngine by lazy {
        PodcastSearchEngine.of(iTunes = iTunesApi, fyyd = fyydApi)
    }

    val downloader: EpisodeDownloader by lazy { EpisodeDownloader() }

    val podcastRepository: PodcastRepository by lazy {
        PodcastRepository(
            podcastDao = database.podcastDao(),
            episodeDao = database.episodeDao(),
            feedFetcher = feedFetcher,
            // Room's own transaction runner: the podcast row and its baseline episodes are
            // committed together, so no worker can observe half a subscription.
            transaction = { block -> database.withTransaction { block() } },
        )
    }

    val episodeRepository: EpisodeRepository by lazy {
        EpisodeRepository(database.episodeDao(), database.podcastDao(), storage)
    }

    val notifier: NewEpisodeNotifier by lazy { NewEpisodeNotifier(context) }

    private val scope = CoroutineScope(Dispatchers.IO)

    /** Episode ids currently in SHARE_PENDING (deduped). */
    private val pendingShareIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    /** Episodes waiting for the "did it send?" answer; drives the bottom sheet. */
    private val _sharePending = MutableStateFlow<Set<Long>>(emptySet())
    val sharePending: StateFlow<Set<Long>> = _sharePending.asStateFlow()

    /** Set to true once the app has been resumed after the most recent share. */
    private val resumedSinceShare = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    /** Called by [com.example.podcastfetcher.work.ShareResultReceiver] once a target is chosen. */
    fun onShareTargetSelected(episodeId: Long) {
        pendingShareIds.add(episodeId)
        _sharePending.value = pendingShareIds.toSet()
    }

    /** Called by the Activity in onResume. */
    fun onAppResumed() {
        synchronized(resumedSinceShare) {
            resumedSinceShare.addAll(pendingShareIds)
        }
    }

    fun hasBeenResumedSinceShare(episodeId: Long): Boolean = resumedSinceShare.contains(episodeId)

    fun clearSharePrompt(episodeId: Long) {
        pendingShareIds.remove(episodeId)
        resumedSinceShare.remove(episodeId)
        _sharePending.value = pendingShareIds.toSet()
    }

    /** Removes a notification group summary when no children remain. */
    fun refreshGroupSummary() {
        scope.launch {
            runCatching {
                val manager = androidx.core.app.NotificationManagerCompat.from(context)
                val statusBar = manager.activeNotifications
                val groupKey = NewEpisodeNotifier.GROUP_KEY
                val children = statusBar.filter {
                    it.notification.group == groupKey && !it.notification.flags.let { flags ->
                        flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0
                    }
                }
                if (children.isEmpty()) {
                    Notifications.cancel(context, Notifications.SUMMARY_ID)
                }
            }
        }
    }

    /** Work manager handle for UI code. */
    val workManager: WorkManager get() = WorkManager.getInstance(context)

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun get(context: Context): AppContainer = instance ?: synchronized(this) {
            instance ?: AppContainer(context.applicationContext).also { instance = it }
        }
    }
}

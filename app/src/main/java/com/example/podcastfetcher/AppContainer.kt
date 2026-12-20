package com.example.podcastfetcher

import android.content.Context
import com.example.podcastfetcher.data.db.AppDatabase
import com.example.podcastfetcher.data.network.EpisodeDownloader
import com.example.podcastfetcher.data.network.FeedClient
import com.example.podcastfetcher.data.repository.RoomPodcastRepository
import com.example.podcastfetcher.data.settings.SettingsStore
import com.example.podcastfetcher.data.storage.EpisodeStorage
import com.example.podcastfetcher.domain.ApplyFirstRunChoice
import com.example.podcastfetcher.domain.CheckForNewEpisodes
import com.example.podcastfetcher.domain.EpisodeActions
import com.example.podcastfetcher.domain.PodcastRepository
import com.example.podcastfetcher.domain.WorkQueue
import com.example.podcastfetcher.work.WorkScheduler
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency container; created once by [PodcastApp]. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val settingsStore = SettingsStore(appContext)

    private val database = AppDatabase.create(appContext)

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
        }
        .build()

    val repository: PodcastRepository = RoomPodcastRepository(
        settingsStore = settingsStore,
        dao = database.episodeDao(),
        feedClient = FeedClient(httpClient),
    )

    val downloader = EpisodeDownloader(httpClient)

    val storage = EpisodeStorage(appContext)

    val workScheduler = WorkScheduler(appContext, settingsStore)

    val workQueue: WorkQueue get() = workScheduler

    val checkForNewEpisodes = CheckForNewEpisodes(repository, workScheduler)

    val applyFirstRunChoice = ApplyFirstRunChoice(repository, workScheduler)

    val episodeActions = EpisodeActions(repository, workScheduler, storage)

    private companion object {
        const val USER_AGENT = "PodcastFetcher/0.1 (Android)"
    }
}

package com.example.podcastfetcher

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.podcastfetcher.core.Notifications
import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.db.AppDatabase
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.repo.AppSettings
import com.example.podcastfetcher.data.repo.PodcastRepository
import com.example.podcastfetcher.data.repo.SubscribeResult
import com.example.podcastfetcher.work.CheckPodcastsWorker
import com.example.podcastfetcher.work.CheckScheduler
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device (instrumentation) integration checks.
 *
 * These run on an emulator/device, so they exercise the real Android SQLite, the real
 * NotificationManager and the real WorkManager scheduler instead of the Robolectric shadows
 * used by the JVM suite. Everything is deterministic: the feed comes from a MockWebServer
 * bound inside the test process, never from the Internet.
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/rss+xml")
                .setBody(FEED_V1)
        }
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        runCatching { server.shutdown() }
    }

    private fun repository() = PodcastRepository(
        podcastDao = db.podcastDao(),
        episodeDao = db.episodeDao(),
        feedFetcher = FeedFetcher(OkHttpClient()),
    )

    private fun feedUrl(): String = server.url("/feed.xml").toString()

    // ------------------------------------------------------------------
    // Real SQLite: constraints, cascade, persistence
    // ------------------------------------------------------------------

    @Test
    fun subscriptionCommitsPodcastAndBaselineTogether() = runBlocking {
        val result = repository().subscribe(feedUrl(), "Hint", null, null)

        assertTrue("expected success, got $result", result is SubscribeResult.Success)
        val podcast = db.podcastDao().getAll().single()
        val episodes = db.episodeDao().getByPodcast(podcast.id)
        assertEquals(1, episodes.size)
        assertEquals(EpisodeStatus.IGNORED_OLD, episodes.single().status)
        assertEquals(0, db.episodeDao().getByStatus(EpisodeStatus.NEW).size)
    }

    @Test
    fun uniqueFeedUrlIsEnforcedByTheDatabase() = runBlocking {
        val subscribed = repository().subscribe(feedUrl())
        assertTrue("subscribe must succeed, got $subscribed", subscribed is SubscribeResult.Success)
        val stored = db.podcastDao().getAll().single()

        var rejected = false
        try {
            db.podcastDao().insert(stored.copy(id = 0))
        } catch (expected: android.database.sqlite.SQLiteConstraintException) {
            rejected = true
        }
        assertTrue("the unique index must reject a duplicate feed url", rejected)
        assertEquals(1, db.podcastDao().getAll().size)
    }

    @Test
    fun unsubscribingCascadesToEpisodes() = runBlocking {
        val result = repository().subscribe(feedUrl())
        assertTrue("subscribe must succeed, got $result", result is SubscribeResult.Success)
        val podcastId = (result as SubscribeResult.Success).podcast.id
        assertEquals(1, db.episodeDao().getByPodcast(podcastId).size)

        repository().unsubscribe(podcastId)

        assertEquals(0, db.podcastDao().getAll().size)
        assertEquals(0, db.episodeDao().getByStatus(EpisodeStatus.IGNORED_OLD).size)
    }

    @Test
    fun episodeOwnershipStaysCorrectAcrossPodcasts() = runBlocking {
        val first = repository().subscribe(feedUrl())
        assertTrue("first subscribe must succeed, got $first", first is SubscribeResult.Success)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/rss+xml")
                .setBody(FEED_V1.replace("The Example Show", "Another Show"))
        }
        val secondUrl = server.url("/other.xml").toString()
        val second = repository().subscribe(secondUrl)
        assertTrue("second subscribe must succeed, got $second", second is SubscribeResult.Success)

        val firstId = (first as SubscribeResult.Success).podcast.id
        val secondId = (second as SubscribeResult.Success).podcast.id
        assertEquals(firstId, db.episodeDao().getByPodcast(firstId).single().podcastId)
        assertEquals(secondId, db.episodeDao().getByPodcast(secondId).single().podcastId)
        assertEquals(2, db.podcastDao().getAll().size)
    }

    // ------------------------------------------------------------------
    // Real WorkManager scheduler
    // ------------------------------------------------------------------

    @Test
    fun periodicCheckIsScheduledAsUniqueWork() {
        val workManager = WorkManager.getInstance(context)

        CheckScheduler.schedulePeriodic(context, AppSettings(checkIntervalMinutes = 60))
        val first = workManager
            .getWorkInfosForUniqueWork(CheckPodcastsWorker.PERIODIC_WORK_NAME).get()
        CheckScheduler.schedulePeriodic(context, AppSettings(checkIntervalMinutes = 60))
        val afterSecond = workManager
            .getWorkInfosForUniqueWork(CheckPodcastsWorker.PERIODIC_WORK_NAME).get()

        assertEquals(1, first.size)
        // WorkInfo does not expose periodicity; the observable contract is a pending unique
        // request that KEEP leaves untouched (asserted below).
        assertEquals(WorkInfo.State.ENQUEUED, first.single().state)
        assertEquals("KEEP must not stack requests", 1, afterSecond.size)
        assertEquals(first.single().id, afterSecond.single().id)
    }

    @Test
    fun manualCheckReplacesThePreviousRun() {
        val workManager = WorkManager.getInstance(context)

        CheckScheduler.checkNow(context)
        val first = workManager
            .getWorkInfosForUniqueWork(CheckPodcastsWorker.ONE_TIME_WORK_NAME).get().single()
        CheckScheduler.checkNow(context)
        val second = workManager
            .getWorkInfosForUniqueWork(CheckPodcastsWorker.ONE_TIME_WORK_NAME).get().single()

        assertEquals(1, workManager
            .getWorkInfosForUniqueWork(CheckPodcastsWorker.ONE_TIME_WORK_NAME).get().size)
        assertTrue("REPLACE must start a fresh run", first.id != second.id)
    }

    // ------------------------------------------------------------------
    // Real NotificationManager
    // ------------------------------------------------------------------

    @Test
    fun notificationChannelsExistOnDevice() {
        val manager = context.getSystemService(NotificationManager::class.java)!!

        Notifications.ensureChannels(context)

        val newEpisodes: NotificationChannel? = manager.getNotificationChannel(Notifications.CHANNEL_NEW_EPISODES)
        val downloads: NotificationChannel? = manager.getNotificationChannel(Notifications.CHANNEL_DOWNLOADS)
        assertNotNull("new episodes channel", newEpisodes)
        assertNotNull("downloads channel", downloads)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, newEpisodes!!.importance)
        assertEquals(NotificationManager.IMPORTANCE_LOW, downloads!!.importance)
    }

    @Test
    fun notificationIdsDoNotCollide() {
        assertTrue(Notifications.newEpisodeId(1L) != Notifications.downloadId(1L))
        assertTrue(Notifications.newEpisodeId(1L) != Notifications.SUMMARY_ID)
        assertEquals(Notifications.newEpisodeId(42L), Notifications.newEpisodeId(42L))
    }

    private companion object {
        val FEED_V1: String = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
              <channel>
                <title>The Example Show</title>
                <itunes:image href="https://example.com/art/show.jpg"/>
                <item>
                  <title>Episode 1</title>
                  <guid isPermaLink="false">ep-1</guid>
                  <pubDate>Mon, 01 Jan 2024 10:00:00 +0000</pubDate>
                  <enclosure url="https://cdn.example.com/audio/ep-1.mp3" length="1024" type="audio/mpeg"/>
                </item>
              </channel>
            </rss>
        """.trimIndent()
    }
}

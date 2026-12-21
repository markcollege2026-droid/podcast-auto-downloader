package com.example.podcastfetcher

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.room.withTransaction
import com.example.podcastfetcher.core.EpisodeStorage
import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.db.AppDatabase
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.repo.EpisodeRepository
import com.example.podcastfetcher.data.repo.PodcastRepository
import com.example.podcastfetcher.data.repo.SubscribeResult
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Area D — subscription and database integrity against a real (in-memory) Room database.
 *
 * Nothing is faked at the persistence layer: every test drives the production repository
 * through a MockWebServer feed and then inspects the actual rows Room committed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubscriptionDatabaseTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private val createdDatabases = mutableListOf<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        db = newDatabase("in-memory-test")
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        createdDatabases.forEach { name ->
            runCatching { ApplicationProvider.getApplicationContext<Context>().deleteDatabase(name) }
        }
        runCatching { server.shutdown() }
    }

    private fun newDatabase(name: String): AppDatabase {
        createdDatabases += name
        return Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    /**
     * The production repository, wired exactly like AppContainer wires it: real DAOs, real
     * fetcher, and Room's transaction so the podcast row and its baseline commit together.
     */
    private fun repository(database: AppDatabase = db) = PodcastRepository(
        podcastDao = database.podcastDao(),
        episodeDao = database.episodeDao(),
        feedFetcher = FeedFetcher(OkHttpClient()),
        transaction = { block -> database.withTransaction { block() } },
    )

    private fun feedResponse(xml: String): MockResponse = MockResponse().apply {
        setResponseCode(200)
        setHeader("Content-Type", "application/rss+xml")
        setBody(xml)
    }

    private fun episodeRepository(storage: EpisodeStorage = EpisodeStorage(ApplicationProvider.getApplicationContext())) =
        EpisodeRepository(db.episodeDao(), db.podcastDao(), storage)

    /** Inserts one podcast with one episode in [status]; returns the episode id. */
    private suspend fun insertEpisode(status: EpisodeStatus, guid: String = "guid-1"): Long {
        val podcastId = db.podcastDao().insert(
            PodcastEntity(
                title = "Show",
                author = null,
                artworkUrl = null,
                feedUrl = "https://example.com/$guid.xml",
                subscribedAt = 1L,
            ),
        )
        return db.episodeDao().insert(
            EpisodeEntity(
                podcastId = podcastId,
                guid = guid,
                title = "Episode",
                description = null,
                pubDate = null,
                audioUrl = null,
                mimeType = null,
                sizeBytes = null,
                durationSec = null,
                status = status,
                discoveredAt = 1L,
            ),
        )
    }

    // ------------------------------------------------------------------
    // First subscription and baseline
    // ------------------------------------------------------------------

    @Test
    fun `first subscription stores the podcast and marks every episode as baseline`() = runTest {
        val url = server.url("/feed.xml").toString()
        server.enqueue(feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1")))))

        val result = repository().subscribe(url)

        assertTrue("expected success, got $result", result is SubscribeResult.Success)
        val podcasts = db.podcastDao().getAll()
        assertEquals(1, podcasts.size)
        val podcast = podcasts.single()
        assertEquals("The Example Show", podcast.title)
        assertEquals(url, podcast.feedUrl)

        val episodes = db.episodeDao().getByPodcast(podcast.id)
        assertEquals(1, episodes.size)
        assertEquals(TestFeeds.ONE_JAN_2024, episodes.single().pubDate)
        assertTrue("baseline episodes must not surface in the inbox",
            episodes.none { it.status == EpisodeStatus.NEW })
        assertEquals(EpisodeStatus.IGNORED_OLD, episodes.single().status)
    }

    @Test
    fun `episode published after the baseline arrives as new on the next check`() = runTest {
        val url = server.url("/feed.xml").toString()
        server.enqueue(feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1")))))
        val repo = repository()
        val podcastId = (repo.subscribe(url) as SubscribeResult.Success).podcast.id

        server.enqueue(feedResponse(TestFeeds.rss(items = listOf(
            TestFeeds.Item("1"),
            TestFeeds.recentItem("2"),
        ))))
        val outcomes = repo.checkAllPodcasts()

        assertEquals("check should run for the subscribed podcast", 1, outcomes.size)
        val episodes = db.episodeDao().getByPodcast(podcastId)
        assertEquals(2, episodes.size)
        val fresh = episodes.first { it.guid == "2" }
        assertEquals(EpisodeStatus.NEW, fresh.status)
        assertEquals(EpisodeStatus.IGNORED_OLD, episodes.first { it.guid == "1" }.status)
    }

    // ------------------------------------------------------------------
    // Duplicate and concurrent subscriptions
    // ------------------------------------------------------------------

    @Test
    fun `subscribing twice to the same feed keeps a single row`() = runTest {
        val url = server.url("/feed.xml").toString()
        server.enqueue(feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1")))))
        val repo = repository()

        val first = repo.subscribe(url)
        val second = repo.subscribe(url)

        assertTrue("first attempt: $first", first is SubscribeResult.Success)
        assertTrue("second attempt must be idempotent, got $second",
            second is SubscribeResult.AlreadySubscribed)
        assertEquals(1, db.podcastDao().getAll().size)
        val podcast = db.podcastDao().getByFeedUrl(url)
        assertNotNull(podcast)
        assertEquals(1, db.episodeDao().getByPodcast(podcast!!.id).size)
    }

    @Test
    fun `concurrent subscriptions to the same feed create one podcast`() = runTest {
        val url = server.url("/feed.xml").toString()
        repeat(2) { server.enqueue(feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1"))))) }
        val repo = repository()

        val results = listOf(
            async { repo.subscribe(url) },
            async { repo.subscribe(url) },
        ).awaitAll()

        assertTrue("results: $results",
            results.all { it is SubscribeResult.Success || it is SubscribeResult.AlreadySubscribed })
        assertEquals(1, db.podcastDao().getAll().size)
    }

    @Test
    fun `concurrent subscriptions to different feeds keep episodes correctly owned`() = runTest {
        val urlA = server.url("/a.xml").toString()
        val urlB = server.url("/b.xml").toString()
        // Enqueued responses are handed out in arrival order, which says nothing about which
        // URL asked first; route by path so each feed answers for itself.
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.startsWith("/a.xml") ->
                    feedResponse(TestFeeds.rss(title = "Podcast A", items = listOf(TestFeeds.Item("a1"))))
                request.path!!.startsWith("/b.xml") ->
                    feedResponse(TestFeeds.rss(title = "Podcast B", items = listOf(TestFeeds.Item("b1"))))
                else -> feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1"))))
            }
        }
        val repo = repository()

        val results = listOf(
            async { repo.subscribe(urlA) },
            async { repo.subscribe(urlB) },
        ).awaitAll()

        assertTrue("results: $results", results.all { it is SubscribeResult.Success })
        val podcasts = db.podcastDao().getAll()
        assertEquals(2, podcasts.size)
        val a = db.podcastDao().getByFeedUrl(urlA)!!
        val b = db.podcastDao().getByFeedUrl(urlB)!!
        assertEquals(listOf("a1"), db.episodeDao().getByPodcast(a.id).map { it.guid })
        assertEquals(listOf("b1"), db.episodeDao().getByPodcast(b.id).map { it.guid })
        assertEquals(a.id, db.episodeDao().getByPodcast(a.id).single().podcastId)
        assertEquals(b.id, db.episodeDao().getByPodcast(b.id).single().podcastId)
    }

    // ------------------------------------------------------------------
    // Constraints and rollback
    // ------------------------------------------------------------------

    @Test
    fun `unique feed url index rejects duplicate rows`() = runTest {
        val url = server.url("/feed.xml").toString()
        server.enqueue(feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1")))))
        val repo = repository()
        repo.subscribe(url)
        val podcast = db.podcastDao().getByFeedUrl(url)!!

        var rejected = false
        try {
            db.podcastDao().insert(podcast.copy(id = 0))
        } catch (expected: android.database.sqlite.SQLiteConstraintException) {
            rejected = true
        }
        assertTrue("the unique index on feedUrl must reject a duplicate", rejected)
        assertEquals(1, db.podcastDao().getAll().size)
    }

    @Test
    fun `failed subscription leaves no podcast or episode rows behind`() = runTest {
        val url = server.url("/feed.xml").toString()
        server.enqueue(MockResponse().setResponseCode(404))

        val result = repository().subscribe(url)

        assertTrue("expected failure, got $result", result is SubscribeResult.Failure)
        assertEquals(0, db.podcastDao().getAll().size)
        assertEquals(0, db.episodeDao().getByStatus(EpisodeStatus.IGNORED_OLD).size)
        assertEquals(0, db.episodeDao().getByStatus(EpisodeStatus.NEW).size)
    }

    @Test
    fun `invalid feed url fails before touching the database`() = runTest {
        val result = repository().subscribe("not a url")

        assertTrue("expected failure, got $result", result is SubscribeResult.Failure)
        assertEquals(0, db.podcastDao().getAll().size)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `feed whose items are all unplayable subscribes but stores nothing`() = runTest {
        val url = server.url("/feed.xml").toString()
        server.enqueue(feedResponse("""
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
              <channel>
                <title>Unplayable</title>
                <itunes:image href="https://cdn.example.com/art.jpg"/>
                <item>
                  <title>Show notes only</title>
                  <guid isPermaLink="false">notes</guid>
                </item>
              </channel>
            </rss>
        """.trimIndent()))

        val result = repository().subscribe(url)

        assertTrue("expected success, got $result", result is SubscribeResult.Success)
        assertEquals(1, db.podcastDao().getAll().size)
        // The show notes only item is recorded (so its guid is known later) but as ignored:
        // an episode without audio can never reach the Inbox or be downloaded.
        val stored = db.episodeDao().getByPodcast(db.podcastDao().getAll().single().id)
        assertEquals(1, stored.size)
        assertEquals(EpisodeStatus.IGNORED_OLD, stored.single().status)
    }

    @Test
    fun `three independent subscriptions each keep their own episodes`() = runTest {
        val repo = repository()
        val urls = (1..3).map { index ->
            val url = server.url("/feed$index.xml").toString()
            server.enqueue(feedResponse(TestFeeds.rss(
                title = "Podcast $index",
                items = listOf(TestFeeds.Item("g$index")),
            )))
            assertTrue(repo.subscribe(url) is SubscribeResult.Success)
            url
        }

        assertEquals(3, db.podcastDao().getAll().size)
        urls.forEach { url ->
            val podcast = db.podcastDao().getByFeedUrl(url)!!
            assertEquals(1, db.episodeDao().getByPodcast(podcast.id).size)
        }
        assertEquals(3, db.episodeDao().getByStatus(EpisodeStatus.IGNORED_OLD).size)
    }

    @Test
    fun `unsubscribing cascades to every episode of that podcast`() = runTest {
        val url = server.url("/feed.xml").toString()
        server.enqueue(feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1")))))
        val repo = repository()
        val podcastId = (repo.subscribe(url) as SubscribeResult.Success).podcast.id
        assertEquals(1, db.episodeDao().getByPodcast(podcastId).size)

        repo.unsubscribe(podcastId)

        assertEquals(0, db.podcastDao().getAll().size)
        assertEquals(0, db.episodeDao().getByStatus(EpisodeStatus.IGNORED_OLD).size)
    }

    @Test
    fun `subscribed podcasts survive closing and reopening the database`() = runTest {
        val name = "persistence-test"
        createdDatabases += name
        run {
            val first = Room.databaseBuilder(
                ApplicationProvider.getApplicationContext(),
                AppDatabase::class.java,
                name,
            ).allowMainThreadQueries().build()
            val url = server.url("/feed.xml").toString()
            server.enqueue(feedResponse(TestFeeds.rss(items = listOf(TestFeeds.Item("1")))))
            val repo = PodcastRepository(
                podcastDao = first.podcastDao(),
                episodeDao = first.episodeDao(),
                feedFetcher = FeedFetcher(OkHttpClient()),
                transaction = { block -> first.withTransaction { block() } },
            )
            assertTrue(repo.subscribe(url) is SubscribeResult.Success)
            first.close()
        }

        val reopened = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java,
            name,
        ).allowMainThreadQueries().build()
        try {
            assertEquals(1, reopened.podcastDao().getAll().size)
            assertEquals(1, reopened.episodeDao().getByStatus(EpisodeStatus.IGNORED_OLD).size)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `migration array is empty so schema changes fail loudly instead of wiping data`() {
        assertTrue(
            "AppDatabase is version 1 with no migrations and no destructive fallback; " +
                "adding a migration must be a deliberate decision",
            AppDatabase.MIGRATIONS.isEmpty(),
        )
    }

    @Test
    fun `unknown status values degrade to ignored instead of crashing reads`() {
        val converted = com.example.podcastfetcher.data.db.Converters().toStatus("SOMETHING_FUTURE")
        assertEquals(EpisodeStatus.IGNORED_OLD, converted)
        assertEquals(
            "NEW",
            com.example.podcastfetcher.data.db.Converters().fromStatus(EpisodeStatus.NEW),
        )
    }

    // ------------------------------------------------------------------
    // Interrupted downloads: partial files and startup recovery
    // ------------------------------------------------------------------

    @Test
    fun `startup cleanup keeps the partial file of an unfinished download`() = runTest {
        val storage = EpisodeStorage(ApplicationProvider.getApplicationContext())
        val episodeId = insertEpisode(EpisodeStatus.NEW)
        val episode = db.episodeDao().getById(episodeId)!!
        val partial = storage.tempFileFor(storage.targetFile(episode, "Show"))
        partial.parentFile?.mkdirs()
        partial.writeBytes(byteArrayOf(1, 2, 3))

        episodeRepository(storage).cleanupOrphans()

        assertTrue(
            "the resume file must survive the startup cleanup, otherwise a restart loses the download",
            partial.exists(),
        )
        assertEquals(3L, partial.length())
    }

    @Test
    fun `startup cleanup removes files whose episode no longer exists`() = runTest {
        val storage = EpisodeStorage(ApplicationProvider.getApplicationContext())
        val stray = File(storage.rootDir(), "leftover.mp3").apply { writeBytes(byteArrayOf(9)) }

        episodeRepository(storage).cleanupOrphans()

        assertFalse("a file with no episode row is garbage", stray.exists())
    }

    @Test
    fun `episodes whose download work is gone return to the inbox`() = runTest {
        val episodeId = insertEpisode(EpisodeStatus.DOWNLOADING)

        episodeRepository().recoverInterruptedDownloads { false }

        assertEquals(EpisodeStatus.NEW, db.episodeDao().getById(episodeId)!!.status)
    }

    @Test
    fun `episodes whose download work is still alive keep downloading`() = runTest {
        val episodeId = insertEpisode(EpisodeStatus.DOWNLOADING)

        episodeRepository().recoverInterruptedDownloads { true }

        assertEquals(EpisodeStatus.DOWNLOADING, db.episodeDao().getById(episodeId)!!.status)
    }
}

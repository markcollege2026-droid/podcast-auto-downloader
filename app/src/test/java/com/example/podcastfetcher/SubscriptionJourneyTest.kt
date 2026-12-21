package com.example.podcastfetcher

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.podcastfetcher.data.api.FyydApi
import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.api.ITunesApi
import com.example.podcastfetcher.data.api.PodcastSearchEngine
import com.example.podcastfetcher.data.db.AppDatabase
import com.example.podcastfetcher.data.model.EpisodeStatus
import com.example.podcastfetcher.data.repo.PodcastRepository
import com.example.podcastfetcher.data.repo.SubscribeResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The layered end-to-end journey for the reported defect:
 *
 * search by name → both directories answer → select → subscribe → feed fetched and parsed →
 * podcast + baseline committed atomically → subscriptions flow updated → a later release shows
 * up in the Inbox → re-checking changes nothing.
 *
 * Nothing here is mocked below the HTTP boundary: real [PodcastSearchEngine], real [ITunesApi]
 * and [FyydApi], real [FeedFetcher], real Room database. MockWebServer plays Apple, fyyd and the
 * podcast host, so the suite never depends on the Internet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubscriptionJourneyTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase

    @Volatile
    private var feedBody: String = TestFeeds.rss(items = listOf(TestFeeds.Item("ep-1")))

    @Before
    fun setUp() {
        feedBody = TestFeeds.rss(items = listOf(TestFeeds.Item("ep-1")))
        server = MockWebServer()
        server.dispatcher = router()
        server.start()
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        runCatching { server.shutdown() }
    }

    /** Routes the three roles one server plays: Apple, fyyd and the podcast host. */
    private fun router() = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path ?: return MockResponse().setResponseCode(404)
            val feed = server.url("/feed.xml").toString()
            return when {
                path.startsWith("/itunes/search") -> json(
                    """{"resultCount":1,"results":[{"collectionId":101,"collectionName":"The Example Show",""" +
                        """"artistName":"Jane Doe","artworkUrl600":"https://example.com/art/show.jpg",""" +
                        """"feedUrl":"$feed"}]}""",
                )
                path.startsWith("/fyyd/search") -> json(
                    """{"data":[{"id":101,"title":"The Example Show","author":"Jane Doe",""" +
                        """"xmlURL":"$feed","imgURL":"https://example.com/art/show.jpg"}]}""",
                )
                path.startsWith("/feed.xml") -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/rss+xml")
                    .setBody(feedBody)
                path.startsWith("/broken.xml") -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html")
                    .setBody(TestFeeds.notAFeed())
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun json(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun engine() = PodcastSearchEngine.of(
        ITunesApi(OkHttpClient(), server.url("/itunes/search").toString()),
        FyydApi(OkHttpClient(), server.url("/fyyd/search").toString()),
    )

    private fun repository() = PodcastRepository(
        podcastDao = db.podcastDao(),
        episodeDao = db.episodeDao(),
        feedFetcher = FeedFetcher(OkHttpClient()),
        transaction = { block -> db.withTransaction { block() } },
    )

    // ------------------------------------------------------------------

    @Test
    fun `both directories answer, the shared feed is returned once`() = runTest {
        val outcome = engine().search("example show")

        assertEquals("no source may fail: ${outcome.failures}", emptyList<String>(), outcome.failures)
        assertEquals(listOf("Apple", "fyyd"), outcome.answered)
        assertEquals("the same feed from two directories collapses to one result",
            1, outcome.results.size)
        assertEquals(server.url("/feed.xml").toString(), outcome.results.single().feedUrl)
        assertEquals("The Example Show", outcome.results.single().title)
    }

    @Test
    fun `subscription journey commits podcast and baseline, then reveals a later release`() = runTest {
        // 1-4: search and select
        val selected = engine().search("example").results.single()

        // 5-10: fetch, parse, create, baseline, atomic commit
        val result = repository().subscribe(
            feedUrl = selected.feedUrl,
            titleHint = selected.title,
            authorHint = selected.author,
            artworkHint = selected.artworkUrl,
        )
        assertTrue("expected success, got $result", result is SubscribeResult.Success)
        val success = result as SubscribeResult.Success
        assertEquals(1, success.baselineCount)

        // 11: the subscriptions flow already carries the new podcast
        val flow = repository().podcasts.first()
        assertEquals(listOf("The Example Show"), flow.map { it.title })
        assertEquals(server.url("/feed.xml").toString(), flow.single().feedUrl)

        // the baseline is stored and invisible in the Inbox
        val episodes = db.episodeDao().getByPodcast(success.podcast.id)
        assertEquals(1, episodes.size)
        assertEquals(EpisodeStatus.IGNORED_OLD, episodes.single().status)
        assertTrue("the baseline must not surface in the Inbox",
            db.episodeDao().getByStatus(EpisodeStatus.NEW).isEmpty())

        // 12: a later release shows up on the next check
        feedBody = TestFeeds.rss(items = listOf(
            TestFeeds.Item("ep-1"),
            TestFeeds.recentItem("ep-2"),
        ))
        val outcomes = repository().checkAllPodcasts()
        assertEquals(1, outcomes.size)
        assertEquals(listOf("ep-2"), outcomes.single().newEpisodes.map { it.guid })
        val inbox = db.episodeDao().getByStatus(EpisodeStatus.NEW)
        assertEquals(listOf("ep-2"), inbox.map { it.guid })
        assertEquals(EpisodeStatus.IGNORED_OLD,
            db.episodeDao().getByPodcast(success.podcast.id).first { it.guid == "ep-1" }.status)

        // repeated checks do not duplicate anything
        val again = repository().checkAllPodcasts()
        assertTrue("second check must find nothing new: ${again.single()}", again.single().newEpisodes.isEmpty())
        assertEquals(2, db.episodeDao().getByPodcast(success.podcast.id).size)
        assertEquals(1, db.podcastDao().getAll().size)
    }

    @Test
    fun `subscribing to the same feed twice keeps one row and reports it honestly`() = runTest {
        val selected = engine().search("example").results.single()
        val repo = repository()

        val first = repo.subscribe(selected.feedUrl, selected.title, selected.author, selected.artworkUrl)
        val second = repo.subscribe(selected.feedUrl, selected.title, selected.author, selected.artworkUrl)

        assertTrue(first is SubscribeResult.Success)
        assertTrue("second attempt must not fail: $second", second is SubscribeResult.AlreadySubscribed)
        assertEquals(1, db.podcastDao().getAll().size)
        assertEquals(1, db.episodeDao().getByStatus(EpisodeStatus.IGNORED_OLD).size)
    }

    @Test
    fun `a feed url that okhttp rejects is a failure, not a crash`() = runTest {
        // Regression for the reported defect: an unparseable URL used to escape as an exception
        // from the fetcher, skipping the repository's result handling and leaving the UI busy.
        val result = repository().subscribe("http://[invalid")

        assertTrue("expected a failure result, got $result", result is SubscribeResult.Failure)
        assertEquals(0, db.podcastDao().getAll().size)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a feed that is not a podcast fails the subscription without writing anything`() = runTest {
        val result = repository().subscribe(server.url("/broken.xml").toString())

        assertTrue("expected a failure result, got $result", result is SubscribeResult.Failure)
        assertEquals(0, db.podcastDao().getAll().size)
        assertEquals(0, db.episodeDao().getByStatus(EpisodeStatus.IGNORED_OLD).size)
    }

    /**
     * Regression for the 10 MB feed cap: a feed above the old threshold must subscribe, and the
     * whole point — every pre-existing episode, including an undated one, stays IGNORED_OLD
     * forever, so later checks can never resurrect old episodes as NEW. The undated episode is
     * the canary: if the baseline had been built from a truncated feed, classifyNewEpisodes would
     * treat it as new on the next check.
     */
    @Test
    fun `a feed above the old 10 MB limit subscribes with a complete baseline`() = runTest {
        val bigDescription = "Show notes ".repeat(4_500) // ~50 KB per episode
        val dated = (1..250).map { i ->
            TestFeeds.Item(
                guid = "big-$i",
                title = "Episode $i",
                pubDate = "Tue, 13 Dec 2033 10:00:00 GMT",
                description = bigDescription,
            )
        }
        val undated = TestFeeds.Item(
            guid = "big-undated",
            title = "Undated episode",
            pubDate = null,
            description = bigDescription,
        )
        feedBody = TestFeeds.rss(items = dated + undated)
        assertTrue(
            "fixture must exceed the old 10 MB threshold, was ${feedBody.length} chars",
            feedBody.length > 10 * 1024 * 1024,
        )

        val result = repository().subscribe(feedUrl = server.url("/feed.xml").toString())

        assertTrue("large feed must subscribe, got $result", result is SubscribeResult.Success)
        val success = result as SubscribeResult.Success
        val total = dated.size + 1
        assertEquals("every episode in the feed must be baselined", total, success.baselineCount)
        val episodes = db.episodeDao().getByPodcast(success.podcast.id)
        assertEquals("no episode of the large feed may be dropped", total, episodes.size)
        assertTrue("every baseline episode must be IGNORED_OLD",
            episodes.all { it.status == EpisodeStatus.IGNORED_OLD })
        assertTrue("baseline must not surface in the Inbox", db.episodeDao().getByStatus(EpisodeStatus.NEW).isEmpty())

        // Re-checking the unchanged large feed must not surface anything, especially the undated
        // episode, which has no date to fall back on if the baseline were incomplete.
        val firstCheck = repository().checkAllPodcasts()
        assertEquals(1, firstCheck.size)
        assertTrue("unchanged feed must yield no new episodes: ${firstCheck.single().newEpisodes}",
            firstCheck.single().newEpisodes.isEmpty())
        assertTrue(db.episodeDao().getByStatus(EpisodeStatus.NEW).isEmpty())

        // A genuinely new episode added later is still detected exactly once.
        feedBody = TestFeeds.rss(
            items = dated + undated + TestFeeds.Item(
                guid = "big-newest",
                title = "The newest episode",
                pubDate = "Wed, 14 Dec 2033 10:00:00 GMT",
                description = "Latest notes",
            ),
        )
        val secondCheck = repository().checkAllPodcasts().single()
        assertTrue("expected outcome, got $secondCheck", secondCheck is CheckOutcome.Success)
        val outcome = secondCheck as CheckOutcome.Success
        assertEquals("exactly the appended episode may be new", 1, outcome.newEpisodes.size)
        assertEquals("The newest episode", outcome.newEpisodes.single().title)
        assertEquals("old episodes must never duplicate",
            total + 1, db.episodeDao().getByPodcast(success.podcast.id).size)
    }
}

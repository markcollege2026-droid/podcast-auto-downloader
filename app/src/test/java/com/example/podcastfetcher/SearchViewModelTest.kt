package com.example.podcastfetcher

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.podcastfetcher.data.api.FeedFetcher
import com.example.podcastfetcher.data.api.PodcastSearchEngine
import com.example.podcastfetcher.data.api.PodcastSearchSource
import com.example.podcastfetcher.data.api.SearchException
import com.example.podcastfetcher.data.db.AppDatabase
import com.example.podcastfetcher.data.db.PodcastEntity
import com.example.podcastfetcher.data.model.PodcastSearchResult
import com.example.podcastfetcher.data.repo.PodcastRepository
import com.example.podcastfetcher.data.repo.SubscribeResult
import com.example.podcastfetcher.ui.search.SearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Search and subscribe state machine, driven entirely by fakes: no network, no real feed.
 *
 * The subscription journey against a real database and real HTTP lives in
 * [SubscriptionJourneyTest]; this class pins the UI-visible behaviour the user reported:
 * the Subscribe button must never stay busy, a second tap must not start a second
 * subscription, and a finished subscription must close the detail sheet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchViewModelTest {

    private lateinit var db: AppDatabase
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
    }

    // ---------------------------------------------------------------- fakes

    private fun show(title: String, feed: String) =
        PodcastSearchResult(collectionId = null, title = title, author = null, artworkUrl = null, feedUrl = feed)

    private class FakeSource(
        override val name: String,
        private val block: suspend (String) -> List<PodcastSearchResult>,
    ) : PodcastSearchSource {
        var calls = 0
        var lastTerm: String? = null

        override suspend fun search(term: String, limit: Int): List<PodcastSearchResult> {
            calls++
            lastTerm = term
            return block(term)
        }
    }

    private class FakeRepository(
        db: AppDatabase,
        private val outcome: (String) -> SubscribeResult,
        private val failure: Exception? = null,
    ) : PodcastRepository(
        podcastDao = db.podcastDao(),
        episodeDao = db.episodeDao(),
        feedFetcher = FeedFetcher(OkHttpClient()),
    ) {
        /** Drives the "already subscribed" markers without waiting for a Room invalidation. */
        val list = kotlinx.coroutines.flow.MutableStateFlow<List<PodcastEntity>>(emptyList())
        override val podcasts: kotlinx.coroutines.flow.Flow<List<PodcastEntity>> = list

        var subscribeCalls = 0
        var lastFeedUrl: String? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun subscribe(
            feedUrl: String,
            titleHint: String?,
            authorHint: String?,
            artworkHint: String?,
        ): SubscribeResult {
            subscribeCalls++
            lastFeedUrl = feedUrl
            gate?.await()
            failure?.let { throw it }
            return outcome(feedUrl)
        }
    }

    private fun podcast(feed: String, title: String = "The Show") = PodcastEntity(
        id = 1,
        title = title,
        author = null,
        artworkUrl = null,
        feedUrl = feed,
        subscribedAt = 1000,
    )

    private fun viewModel(
        repository: PodcastRepository,
        source: PodcastSearchSource,
    ) = SearchViewModel(
        ApplicationProvider.getApplicationContext(),
        repository,
        PodcastSearchEngine(listOf(source)),
    )

    private fun subscribedOk(feed: String) =
        SubscribeResult.Success(podcast(feed), baselineCount = 3)

    // ---------------------------------------------------------------- search

    @Test
    fun `a burst of keystrokes results in one debounced search`() = runTest(dispatcher) {
        val source = FakeSource("Apple") { listOf(show("Result", "https://example.com/feed")) }
        val model = viewModel(FakeRepository(db, ::subscribedOk), source)

        model.onQueryChanged("t")
        model.onQueryChanged("th")
        model.onQueryChanged("the")
        advanceTimeBy(SearchViewModel.DEBOUNCE_MS - 1)
        runCurrent()
        assertEquals("Nothing must run before the debounce window closes", 0, source.calls)

        advanceUntilIdle()

        assertEquals(1, source.calls)
        assertEquals("the", source.lastTerm)
        assertEquals(listOf("Result"), model.state.value.results.map { it.title })
    }

    @Test
    fun `a blank query clears the list without touching the directory`() = runTest(dispatcher) {
        val source = FakeSource("Apple") { listOf(show("Result", "https://example.com/feed")) }
        val model = viewModel(FakeRepository(db, ::subscribedOk), source)

        model.onQueryChanged("   ")
        advanceUntilIdle()

        assertEquals(0, source.calls)
        assertTrue(model.state.value.results.isEmpty())
        assertFalse(model.state.value.hasSearched)
        assertFalse(model.state.value.isLoading)
    }

    @Test
    fun `the query is trimmed and collapsed before it reaches the directory`() = runTest(dispatcher) {
        val source = FakeSource("Apple") { emptyList() }
        val model = viewModel(FakeRepository(db, ::subscribedOk), source)

        model.onQueryChanged("   the    daily   show ")
        advanceUntilIdle()

        assertEquals("the daily show", source.lastTerm)
    }

    @Test
    fun `a search failure shows the message and stops the spinner`() = runTest(dispatcher) {
        val source = FakeSource("Apple") { throw SearchException("HTTP 403") }
        val model = viewModel(FakeRepository(db, ::subscribedOk), source)

        model.onQueryChanged("news")
        advanceUntilIdle()

        val state = model.state.value
        assertFalse(state.isLoading)
        // The engine prefixes the directory name so the user knows which source failed.
        assertEquals("Could not search Apple. Apple: HTTP 403", state.error)
        assertTrue(state.hasSearched)
    }

    @Test
    fun `cancelling a search by typing again never reports an error`() = runTest(dispatcher) {
        val source = FakeSource("Apple") { term ->
            if (term == "old") delay(10_000)
            listOf(show("New result", "https://example.com/new"))
        }
        val model = viewModel(FakeRepository(db, ::subscribedOk), source)

        model.onQueryChanged("old")
        advanceTimeBy(SearchViewModel.DEBOUNCE_MS + 1)
        runCurrent()
        model.onQueryChanged("new")
        advanceUntilIdle()

        val state = model.state.value
        assertNull("A superseded search must not surface as a failure", state.error)
        assertEquals(listOf("New result"), state.results.map { it.title })
    }

    @Test
    fun `a late answer from a superseded query cannot overwrite newer results`() = runTest(dispatcher) {
        val slow = CompletableDeferred<Unit>()
        val source = FakeSource("Apple") { term ->
            if (term == "slow") {
                slow.await()
                listOf(show("Stale", "https://example.com/stale"))
            } else {
                listOf(show("Fresh", "https://example.com/fresh"))
            }
        }
        val model = viewModel(FakeRepository(db, ::subscribedOk), source)

        model.onQueryChanged("slow")
        advanceTimeBy(SearchViewModel.DEBOUNCE_MS + 1)
        runCurrent()
        model.onQueryChanged("fresh")
        advanceUntilIdle()
        assertEquals(listOf("Fresh"), model.state.value.results.map { it.title })

        // The old query now completes: its result must be dropped.
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Fresh"), model.state.value.results.map { it.title })
    }

    @Test
    fun `retry re-runs the current query`() = runTest(dispatcher) {
        val source = FakeSource("Apple") { listOf(show("Result", "https://example.com/feed")) }
        val model = viewModel(FakeRepository(db, ::subscribedOk), source)

        model.onQueryChanged("news")
        advanceUntilIdle()
        val first = source.calls

        model.retry()
        advanceUntilIdle()

        assertEquals(first + 1, source.calls)
        assertEquals("news", source.lastTerm)
    }

    // ------------------------------------------------------------- subscribe

    @Test
    fun `a successful subscription shows the baseline count and closes the sheet`() = runTest(dispatcher) {
        val repository = FakeRepository(db, ::subscribedOk)
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })

        model.subscribe(show("The Show", "https://example.com/feed"))
        advanceUntilIdle()

        val state = model.state.value
        assertEquals(1, repository.subscribeCalls)
        assertEquals("https://example.com/feed", repository.lastFeedUrl)
        assertNull("The button must be released", state.subscribingFeedUrl)
        assertEquals("https://example.com/feed", state.subscribedFeedUrl)
        assertTrue(state.message!!.contains("Subscribed to The Show"))
        assertTrue(state.message!!.contains("3 existing episodes ignored"))
    }

    @Test
    fun `a failed subscription keeps the sheet open and explains why`() = runTest(dispatcher) {
        val repository = FakeRepository(
            db,
            outcome = { SubscribeResult.Failure("Server returned HTTP 503") },
        )
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })

        model.subscribe(show("The Show", "https://example.com/feed"))
        advanceUntilIdle()

        val state = model.state.value
        assertNull(state.subscribingFeedUrl)
        assertNull("A failure must not close the sheet", state.subscribedFeedUrl)
        assertEquals("Could not subscribe: Server returned HTTP 503", state.message)
    }

    @Test
    fun `an already subscribed podcast is reported and closes the sheet`() = runTest(dispatcher) {
        val repository = FakeRepository(db, outcome = { SubscribeResult.AlreadySubscribed(podcast(it)) })
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })

        model.subscribe(show("The Show", "https://example.com/feed"))
        advanceUntilIdle()

        assertEquals("Already subscribed to The Show", model.state.value.message)
        assertEquals("https://example.com/feed", model.state.value.subscribedFeedUrl)
    }

    @Test
    fun `rapid double taps start exactly one subscription`() = runTest(dispatcher) {
        val repository = FakeRepository(db, ::subscribedOk)
        repository.gate = CompletableDeferred()
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })
        val result = show("The Show", "https://example.com/feed")

        model.subscribe(result)
        runCurrent()
        assertEquals("The first tap marks the button busy", "https://example.com/feed", model.state.value.subscribingFeedUrl)

        model.subscribe(result)
        model.subscribe(result)
        runCurrent()
        assertEquals("Further taps while busy must be ignored", 1, repository.subscribeCalls)

        repository.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, repository.subscribeCalls)
        assertNull(model.state.value.subscribingFeedUrl)
    }

    @Test
    fun `an exception from the repository still releases the button`() = runTest(dispatcher) {
        val repository = FakeRepository(
            db,
            outcome = { error("unreachable") },
            failure = IllegalStateException("database is locked"),
        )
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })

        model.subscribe(show("The Show", "https://example.com/feed"))
        advanceUntilIdle()

        val state = model.state.value
        assertNull("The Subscribe button must never stay busy", state.subscribingFeedUrl)
        assertEquals("Could not subscribe: database is locked", state.message)
        assertNull(state.subscribedFeedUrl)
    }

    @Test
    fun `a second subscription can start once the first one finished`() = runTest(dispatcher) {
        val repository = FakeRepository(db, ::subscribedOk)
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })

        model.subscribe(show("First", "https://example.com/one"))
        advanceUntilIdle()
        model.subscribe(show("Second", "https://example.com/two"))
        advanceUntilIdle()

        assertEquals(2, repository.subscribeCalls)
        assertEquals("https://example.com/two", model.state.value.subscribedFeedUrl)
    }

    @Test
    fun `the busy flag is scoped to the feed being subscribed`() = runTest(dispatcher) {
        val repository = FakeRepository(db, ::subscribedOk)
        repository.gate = CompletableDeferred()
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })

        model.subscribe(show("The Show", "https://example.com/feed"))
        runCurrent()

        assertEquals("https://example.com/feed", model.state.value.subscribingFeedUrl)
        repository.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(model.state.value.subscribingFeedUrl)
    }

    @Test
    fun `the manual URL path validates before it touches the repository`() = runTest(dispatcher) {
        val repository = FakeRepository(db, ::subscribedOk)
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })

        model.subscribeManualUrl("ftp://example.com/feed")
        advanceUntilIdle()
        assertEquals(0, repository.subscribeCalls)
        assertEquals("Enter a valid http:// or https:// URL", model.state.value.message)

        model.subscribeManualUrl("example.com/feed.xml")
        advanceUntilIdle()
        assertEquals(1, repository.subscribeCalls)
        assertEquals("https://example.com/feed.xml", repository.lastFeedUrl)
    }

    @Test
    fun `the subscribed set tracks the podcast flow`() = runTest(dispatcher) {
        val repository = FakeRepository(db, ::subscribedOk)
        val model = viewModel(repository, FakeSource("Apple") { emptyList() })
        advanceUntilIdle()
        assertTrue(model.state.value.subscribedFeedUrls.isEmpty())

        repository.list.value = listOf(podcast("https://example.com/feed"))
        advanceUntilIdle()

        assertEquals(setOf("https://example.com/feed"), model.state.value.subscribedFeedUrls)
    }
}

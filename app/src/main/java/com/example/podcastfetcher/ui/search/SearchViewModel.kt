package com.example.podcastfetcher.ui.search

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.data.api.PodcastSearchEngine
import com.example.podcastfetcher.data.api.SearchException
import com.example.podcastfetcher.data.model.PodcastSearchResult
import com.example.podcastfetcher.data.repo.PodcastRepository
import com.example.podcastfetcher.data.repo.SubscribeResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val isLoading: Boolean = false,
    val results: List<PodcastSearchResult> = emptyList(),
    val error: String? = null,
    val subscribedFeedUrls: Set<String> = emptySet(),
    val subscribingFeedUrl: String? = null,
    val message: String? = null,
    val hasSearched: Boolean = false,
    /**
     * Feed URL of the podcast that has just been subscribed (or found already subscribed).
     * The search screen watches this to close the detail sheet once the work has finished.
     */
    val subscribedFeedUrl: String? = null,
)

/**
 * Search and subscribe state.
 *
 * The two collaborators are constructor parameters with production defaults so the subscribe
 * journey (including failure and concurrency paths) can be driven by tests without touching the
 * network or the real database.
 */
class SearchViewModel @JvmOverloads constructor(
    application: Application,
    private val repository: PodcastRepository =
        (application as PodcastFetcherApp).container.podcastRepository,
    private val searchEngine: PodcastSearchEngine =
        (application as PodcastFetcherApp).container.searchEngine,
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    /**
     * Incremented for every new query. A cancelled search compares its generation before writing
     * state, so a late answer can never overwrite the results of a newer query.
     */
    private var searchGeneration = 0

    init {
        viewModelScope.launch {
            repository.podcasts.collect { podcasts ->
                _state.update { it.copy(subscribedFeedUrls = podcasts.map { p -> p.feedUrl }.toSet()) }
            }
        }
    }

    /** Debounced (400 ms) query update, triggered from the text field. */
    fun onQueryChanged(newQuery: String) {
        _state.update { it.copy(query = newQuery, error = null) }
        searchJob?.cancel()
        val generation = ++searchGeneration
        if (newQuery.trim().isEmpty()) {
            _state.update { it.copy(results = emptyList(), isLoading = false, hasSearched = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            runSearch(newQuery, generation)
        }
    }

    fun retry() {
        val query = _state.value.query
        if (query.isBlank()) return
        searchJob?.cancel()
        val generation = ++searchGeneration
        searchJob = viewModelScope.launch { runSearch(query, generation) }
    }

    private suspend fun runSearch(query: String, generation: Int) {
        _state.update { it.copy(isLoading = true, error = null) }
        try {
            val outcome = searchEngine.search(query)
            if (generation != searchGeneration) return
            _state.update {
                it.copy(
                    isLoading = false,
                    results = outcome.results,
                    hasSearched = true,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            // A superseded search must not surface as "Search failed".
            throw e
        } catch (e: SearchException) {
            if (generation != searchGeneration) return
            _state.update {
                it.copy(isLoading = false, results = emptyList(), error = e.message, hasSearched = true)
            }
        } catch (e: Exception) {
            if (generation != searchGeneration) return
            _state.update {
                it.copy(
                    isLoading = false,
                    results = emptyList(),
                    error = e.message ?: "Search failed",
                    hasSearched = true,
                )
            }
        }
    }

    /** Subscribes to a search result (the feed URL comes from the directories, never typed). */
    fun subscribe(result: PodcastSearchResult) {
        runSubscribe(
            feedUrl = result.feedUrl,
            titleHint = result.title,
            authorHint = result.author,
            artworkHint = result.artworkUrl,
        )
    }

    /** Fallback: subscribe with a manually entered feed URL (validated and parsed first). */
    fun subscribeManualUrl(rawUrl: String) {
        val url = normalizeUrl(rawUrl)
        if (url == null) {
            _state.update { it.copy(message = "Enter a valid http:// or https:// URL") }
            return
        }
        runSubscribe(feedUrl = url)
    }

    /**
     * One subscription at a time.
     *
     * [subscribingFeedUrl] is set synchronously, before the coroutine starts, so a second tap
     * during the fetch is ignored instead of fetching the feed twice and letting the two runs
     * clear each other's busy state. The busy flag is always released in `finally`, whatever the
     * repository returns or throws.
     */
    private fun runSubscribe(
        feedUrl: String,
        titleHint: String? = null,
        authorHint: String? = null,
        artworkHint: String? = null,
    ) {
        if (_state.value.subscribingFeedUrl != null) return
        _state.update { it.copy(subscribingFeedUrl = feedUrl, message = null) }
        viewModelScope.launch {
            try {
                val outcome = repository.subscribe(
                    feedUrl = feedUrl,
                    titleHint = titleHint,
                    authorHint = authorHint,
                    artworkHint = artworkHint,
                )
                val message = when (outcome) {
                    is SubscribeResult.Success ->
                        "Subscribed to ${outcome.podcast.title}. " +
                            "${outcome.baselineCount} existing episodes ignored."
                    is SubscribeResult.AlreadySubscribed -> "Already subscribed to ${outcome.podcast.title}"
                    is SubscribeResult.Failure -> "Could not subscribe: ${outcome.message}"
                }
                _state.update {
                    it.copy(
                        message = message,
                        subscribedFeedUrl = when (outcome) {
                            is SubscribeResult.Success -> outcome.podcast.feedUrl
                            is SubscribeResult.AlreadySubscribed -> outcome.podcast.feedUrl
                            is SubscribeResult.Failure -> it.subscribedFeedUrl
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The repository promises a SubscribeResult, but a database or I/O error outside
                // that contract must still surface as a message rather than a stuck button.
                _state.update {
                    it.copy(message = "Could not subscribe: ${e.message ?: "unexpected error"}")
                }
            } finally {
                _state.update { it.copy(subscribingFeedUrl = null) }
            }
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    /** Called by the screen once the detail sheet has closed. */
    fun consumeSubscribedSignal() {
        _state.update { it.copy(subscribedFeedUrl = null) }
    }

    companion object {
        const val DEBOUNCE_MS = 400L

        /**
         * Accepts http/https only; adds https:// when the scheme is missing.
         * Returns null for other schemes (ftp:, file:, content:, javascript:, …), for schemeless
         * values with no host, and for anything containing whitespace.
         */
        fun normalizeUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null

            val schemeMatch = Regex("^([a-zA-Z][a-zA-Z0-9+\\-]*):(.*)$").find(trimmed)
            val candidate = if (schemeMatch != null) {
                val scheme = schemeMatch.groupValues[1].lowercase()
                val rest = schemeMatch.groupValues[2]
                when {
                    scheme == "http" || scheme == "https" ->
                        scheme + "://" + rest.trimStart('/')
                    // "host:8080/path" without a scheme: a port, not a URL scheme.
                    rest.isNotEmpty() && rest[0].isDigit() -> "https://$trimmed"
                    else -> return null
                }
            } else {
                "https://$trimmed"
            }
            val authority = candidate.substringAfter("://").substringBefore('/').substringBefore('?')
            if (authority.isBlank() || authority.startsWith(":") || authority.endsWith(":")) return null
            return candidate
        }
    }
}

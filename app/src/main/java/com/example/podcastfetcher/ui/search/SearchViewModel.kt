package com.example.podcastfetcher.ui.search

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.podcastfetcher.PodcastFetcherApp
import com.example.podcastfetcher.data.api.SearchException
import com.example.podcastfetcher.data.model.PodcastSearchResult
import com.example.podcastfetcher.data.repo.SubscribeResult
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
)

class SearchViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as PodcastFetcherApp).container
    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            container.podcastRepository.podcasts.collect { podcasts ->
                _state.update { it.copy(subscribedFeedUrls = podcasts.map { p -> p.feedUrl }.toSet()) }
            }
        }
    }

    /** Debounced (400 ms) query update, triggered from the text field. */
    fun onQueryChanged(newQuery: String) {
        _state.update { it.copy(query = newQuery, error = null) }
        searchJob?.cancel()
        if (newQuery.trim().isEmpty()) {
            _state.update { it.copy(results = emptyList(), isLoading = false, hasSearched = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            runSearch(newQuery)
        }
    }

    fun retry() {
        val query = _state.value.query
        if (query.isBlank()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch { runSearch(query) }
    }

    private suspend fun runSearch(query: String) {
        _state.update { it.copy(isLoading = true, error = null) }
        try {
            val outcome = container.searchEngine.search(query)
            _state.update {
                it.copy(
                    isLoading = false,
                    results = outcome.results,
                    hasSearched = true,
                    error = null,
                )
            }
        } catch (e: SearchException) {
            _state.update { it.copy(isLoading = false, results = emptyList(), error = e.message, hasSearched = true) }
        } catch (e: Exception) {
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

    /** Subscribes to a search result (the feed URL comes from iTunes, never typed by the user). */
    fun subscribe(result: PodcastSearchResult) {
        viewModelScope.launch {
            _state.update { it.copy(subscribingFeedUrl = result.feedUrl) }
            val outcome = container.podcastRepository.subscribe(
                feedUrl = result.feedUrl,
                titleHint = result.title,
                authorHint = result.author,
                artworkHint = result.artworkUrl,
            )
            val message = when (outcome) {
                is SubscribeResult.Success ->
                    "Subscribed to ${outcome.podcast.title}. ${outcome.baselineCount} existing episodes ignored."
                is SubscribeResult.AlreadySubscribed -> "Already subscribed to ${outcome.podcast.title}"
                is SubscribeResult.Failure -> "Could not subscribe: ${outcome.message}"
            }
            _state.update { it.copy(subscribingFeedUrl = null, message = message) }
        }
    }

    /** Fallback: subscribe with a manually entered feed URL (validated and parsed first). */
    fun subscribeManualUrl(rawUrl: String) {
        val url = normalizeUrl(rawUrl)
        if (url == null) {
            _state.update { it.copy(message = "Enter a valid http:// or https:// URL") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(subscribingFeedUrl = url) }
            val outcome = container.podcastRepository.subscribe(feedUrl = url)
            val message = when (outcome) {
                is SubscribeResult.Success ->
                    "Subscribed to ${outcome.podcast.title}. ${outcome.baselineCount} existing episodes ignored."
                is SubscribeResult.AlreadySubscribed -> "Already subscribed to ${outcome.podcast.title}"
                is SubscribeResult.Failure -> "Could not subscribe: ${outcome.message}"
            }
            _state.update { it.copy(subscribingFeedUrl = null, message = message) }
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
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

package com.example.podcastfetcher.data.api

import com.example.podcastfetcher.data.model.PodcastSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** One directory that can answer a podcast search. */
interface PodcastSearchSource {
    /** Human-readable name, used in failure messages. */
    val name: String

    suspend fun search(term: String, limit: Int): List<PodcastSearchResult>
}

/**
 * Multi-directory search, modelled on the Tempo app's discovery engine.
 *
 * Tempo answers a search from more than one directory (fyyd first, Apple as the fallback) instead
 * of relying on Apple alone. This engine merges every configured source in priority order and
 * de-duplicates by feed URL, so a query that Apple's catalogue misses still finds its show in the
 * open directory — which is exactly the case that used to return "No podcasts found".
 *
 * Sources are queried concurrently. A source that fails does not fail the search: the remaining
 * answers are still shown, and the failure is only reported when nothing at all came back.
 */
class PodcastSearchEngine(private val sources: List<PodcastSearchSource>) {

    /**
     * @param results merged, de-duplicated results in source priority order.
     * @param failures names of sources that could not answer.
     * @param answered names of sources that answered (possibly with zero results).
     */
    data class Outcome(
        val results: List<PodcastSearchResult>,
        val failures: List<String> = emptyList(),
        val answered: List<String> = emptyList(),
    )

    /**
     * Searches every source and merges the answers.
     *
     * Each source is asked for [limit] results, so a merged page holds at most one page per
     * source; duplicates across directories collapse to their first occurrence.
     *
     * @throws SearchException when no source answered and at least one failed; the message is
     *   safe to show to the user.
     */
    suspend fun search(term: String, limit: Int = DEFAULT_LIMIT): Outcome {
        val query = normalizeQuery(term)
        if (query.isEmpty() || sources.isEmpty()) return Outcome(emptyList())

        val attempts = coroutineScope {
            sources.map { source -> async { attempt(source, query, limit) } }.awaitAll()
        }

        val merged = LinkedHashMap<String, PodcastSearchResult>()
        val answered = mutableListOf<String>()
        val failures = mutableListOf<String>()
        for (attempt in attempts) {
            if (attempt.error != null) {
                failures += attempt.name
                continue
            }
            answered += attempt.name
            for (result in attempt.results) merged.putIfAbsent(result.feedUrl.trim(), result)
        }

        if (merged.isEmpty() && failures.isNotEmpty()) {
            throw SearchException(failureMessage(answered, attempts.filter { it.error != null }))
        }
        return Outcome(merged.values.toList(), failures, answered)
    }

    private class Attempt(
        val name: String,
        val results: List<PodcastSearchResult>,
        val error: Exception?,
    )

    private suspend fun attempt(source: PodcastSearchSource, term: String, limit: Int): Attempt =
        try {
            Attempt(source.name, source.search(term, limit), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Attempt(source.name, emptyList(), e)
        }

    /**
     * Names the directories that failed **and** why. A connection problem is only one of the
     * possible reasons — an HTTP error, a blocked cleartext request or a caller-side mistake used
     * to be reported as "check your connection", which is misleading.
     */
    private fun failureMessage(answered: List<String>, failed: List<Attempt>): String {
        val details = failed.joinToString("; ") { "${it.name}: ${reason(it.error)}" }
        val names = spoken(failed.map { it.name })
        return if (answered.isEmpty()) {
            "Could not search $names. $details"
        } else {
            "No results from ${spoken(answered)}; $details"
        }
    }

    private fun reason(error: Exception?): String {
        val message = error?.message?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
        return message ?: error?.javaClass?.simpleName ?: "unknown error"
    }

    private fun spoken(names: List<String>): String = when (names.size) {
        0 -> "the podcast directories"
        1 -> names.first()
        2 -> "${names[0]} or ${names[1]}"
        else -> names.dropLast(1).joinToString(", ") + " or " + names.last()
    }

    companion object {
        const val DEFAULT_LIMIT = 25

        private val WHITESPACE = Regex("\\s+")

        /** Trims and collapses runs of whitespace; an empty query must not reach the network. */
        fun normalizeQuery(raw: String): String = raw.trim().replace(WHITESPACE, " ")

        /** Apple's directory, kept first so familiar results stay at the top of the list. */
        fun apple(api: ITunesApi): PodcastSearchSource = object : PodcastSearchSource {
            override val name = "Apple"
            override suspend fun search(term: String, limit: Int) = api.search(term, limit)
        }

        /** The open fyyd directory Tempo uses; it finds feeds Apple's catalogue does not carry. */
        fun fyyd(api: FyydApi): PodcastSearchSource = object : PodcastSearchSource {
            override val name = "fyyd"
            override suspend fun search(term: String, limit: Int) = api.search(term, limit)
        }

        /** Apple first, then fyyd — Tempo's extra recall without changing the top results. */
        fun of(iTunes: ITunesApi, fyyd: FyydApi): PodcastSearchEngine =
            PodcastSearchEngine(listOf(apple(iTunes), fyyd(fyyd)))
    }
}

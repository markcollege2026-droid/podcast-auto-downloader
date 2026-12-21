package com.example.podcastfetcher.data.api

import com.example.podcastfetcher.data.model.PodcastSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** One raw element of the iTunes Search API "results" array. */
@Serializable
data class ITunesPodcastDto(
    @SerialName("collectionId") val collectionId: Long? = null,
    @SerialName("collectionName") val collectionName: String? = null,
    @SerialName("artistName") val artistName: String? = null,
    @SerialName("artworkUrl100") val artworkUrl100: String? = null,
    @SerialName("artworkUrl600") val artworkUrl600: String? = null,
    @SerialName("feedUrl") val feedUrl: String? = null,
    @SerialName("trackCount") val trackCount: Int? = null,
    @SerialName("primaryGenreName") val primaryGenreName: String? = null,
)

@Serializable
data class ITunesSearchResponse(
    @SerialName("resultCount") val resultCount: Int = 0,
    @SerialName("results") val results: List<ITunesPodcastDto> = emptyList(),
)

/** Thrown for any search failure; [message] is safe to show to the user. */
class SearchException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Client for the public Apple iTunes Search API (no API key required).
 *
 * The JSON is parsed with kotlinx.serialization using lenient settings, and results without a
 * usable http(s) feedUrl are dropped: subscribing is only possible when a feed URL is known.
 */
class ITunesApi(
    private val client: OkHttpClient,
    private val baseUrl: String = BASE_URL,
    private val json: Json = DEFAULT_JSON,
) {
    suspend fun search(term: String, limit: Int = 25): List<PodcastSearchResult> =
        withContext(Dispatchers.IO) {
            val query = term.trim()
            if (query.isEmpty()) return@withContext emptyList()
            val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("media", "podcast")
                ?.addQueryParameter("entity", "podcast")
                ?.addQueryParameter("limit", limit.toString())
                ?.addQueryParameter("term", query)
                ?.build()
                ?: throw SearchException("Invalid search URL")

            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val body = try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw SearchException("Search failed (HTTP ${response.code})")
                    }
                    response.body?.string() ?: throw SearchException("Empty response from the search API")
                }
            } catch (e: SearchException) {
                throw e
            } catch (e: IOException) {
                throw SearchException("Could not reach iTunes. Check your connection.", e)
            }

            parseSearchResponse(body)
        }

    companion object {
        const val BASE_URL = "https://itunes.apple.com/search"
        private const val USER_AGENT = "PodcastFetcher/1.0 (Android)"

        val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            explicitNulls = false
        }

        /**
         * Parses a search response body, dropping entries with no usable feed URL.
         * Exposed (and static) so it can be unit tested against a JSON fixture.
         */
        fun parseSearchResponse(
            body: String,
            json: Json = DEFAULT_JSON,
        ): List<PodcastSearchResult> {
            val response = try {
                json.decodeFromString(ITunesSearchResponse.serializer(), body)
            } catch (e: Exception) {
                throw SearchException("Unexpected response from the search API", e)
            }
            return response.results.mapNotNull { dto -> dto.toResult() }
        }

        private fun ITunesPodcastDto.toResult(): PodcastSearchResult? {
            val feed = feedUrl?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                ?: return null
            val name = collectionName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return PodcastSearchResult(
                collectionId = collectionId,
                title = name,
                author = artistName?.trim()?.takeIf { it.isNotEmpty() },
                artworkUrl = artworkUrl600?.trim()?.takeIf { it.isNotEmpty() }
                    ?: artworkUrl100?.trim()?.takeIf { it.isNotEmpty() },
                feedUrl = feed,
            )
        }
    }
}

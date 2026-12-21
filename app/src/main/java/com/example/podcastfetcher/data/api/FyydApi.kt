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

/**
 * One raw element of the fyyd "search/podcast" `data` array.
 *
 * fyyd is the open podcast directory the Tempo app searches first; it indexes feeds that are not
 * in Apple's catalogue at all, which is why a query can find a show there and not in iTunes.
 */
@Serializable
data class FyydPodcastDto(
    @SerialName("id") val id: Long? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("author") val author: String? = null,
    @SerialName("xmlURL") val xmlUrl: String? = null,
    @SerialName("smallImageURL") val smallImageUrl: String? = null,
    @SerialName("thumbImageURL") val thumbImageUrl: String? = null,
    @SerialName("imgURL") val imgUrl: String? = null,
    @SerialName("language") val language: String? = null,
)

@Serializable
data class FyydSearchResponse(
    @SerialName("data") val data: List<FyydPodcastDto> = emptyList(),
)

/**
 * Client for the public fyyd podcast directory (no API key required).
 *
 * Same contract as [ITunesApi]: results without a usable http(s) feed URL or without a title are
 * dropped, because subscribing is only possible when a feed URL is known. Artwork prefers the
 * small cover (fyyd serves several sizes, and a search list does not need the large one).
 */
class FyydApi(
    private val client: OkHttpClient,
    private val baseUrl: String = BASE_URL,
    private val json: Json = DEFAULT_JSON,
) {
    suspend fun search(term: String, limit: Int = DEFAULT_COUNT): List<PodcastSearchResult> =
        withContext(Dispatchers.IO) {
            val query = term.trim()
            if (query.isEmpty()) return@withContext emptyList()
            val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("term", query)
                ?.addQueryParameter("count", limit.coerceIn(1, MAX_COUNT).toString())
                ?.build()
                ?: throw SearchException("Invalid fyyd search URL")

            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val body = try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw SearchException("fyyd search failed (HTTP ${response.code})")
                    }
                    response.body?.string() ?: throw SearchException("Empty response from fyyd")
                }
            } catch (e: SearchException) {
                throw e
            } catch (e: IOException) {
                throw SearchException("Could not reach fyyd. Check your connection.", e)
            }

            parseSearchResponse(body)
        }

    companion object {
        const val BASE_URL = "https://api.fyyd.de/0.2/search/podcast"
        const val DEFAULT_COUNT = 24
        const val MAX_COUNT = 50
        private const val USER_AGENT = "PodcastFetcher/1.0 (Android)"

        val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            explicitNulls = false
        }

        /**
         * Parses a fyyd response body, dropping entries without a usable feed URL or a title.
         * Exposed (and static) so it can be unit tested against a JSON fixture.
         */
        fun parseSearchResponse(
            body: String,
            json: Json = DEFAULT_JSON,
        ): List<PodcastSearchResult> {
            val response = try {
                json.decodeFromString(FyydSearchResponse.serializer(), body)
            } catch (e: Exception) {
                throw SearchException("Unexpected response from fyyd", e)
            }
            val seen = LinkedHashSet<String>()
            return response.data.mapNotNull { dto -> dto.toResult() }
                .filter { seen.add(it.feedUrl) }
        }

        private fun FyydPodcastDto.toResult(): PodcastSearchResult? {
            val feed = xmlUrl?.trim()?.takeIf { isHttpUrl(it) } ?: return null
            val name = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return PodcastSearchResult(
                collectionId = id,
                title = name,
                author = author?.trim()?.takeIf { it.isNotEmpty() },
                artworkUrl = firstNonBlank(smallImageUrl, thumbImageUrl, imgUrl),
                feedUrl = feed,
            )
        }

        /** fyyd occasionally serves an empty or relative artwork field; only http(s) is usable. */
        private fun firstNonBlank(vararg values: String?): String? = values
            .asSequence()
            .mapNotNull { it?.trim() }
            .firstOrNull { isHttpUrl(it) }
    }
}

/** True for absolute http:// and https:// URLs; directory data is not allowed to guess a scheme. */
internal fun isHttpUrl(value: String): Boolean =
    (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)) &&
        !value.contains(' ')

package com.example.podcastfetcher.data.api

import com.example.podcastfetcher.data.parser.FeedParseException
import com.example.podcastfetcher.data.parser.RssParser
import com.example.podcastfetcher.data.model.ParsedFeed
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Result of a conditional feed request. */
sealed interface FeedFetchResult {
    /** The server answered 304: nothing changed since the last check. */
    data object NotModified : FeedFetchResult

    /** The feed was downloaded and parsed. [etag]/[lastModified] are the new validators. */
    data class Success(
        val feed: ParsedFeed,
        val etag: String?,
        val lastModified: String?,
    ) : FeedFetchResult

    /** Anything that went wrong. [message] is user-presentable. */
    data class Failure(val message: String, val cause: Throwable? = null) : FeedFetchResult
}

/**
 * Downloads RSS feeds with conditional requests (ETag / If-None-Match and
 * Last-Modified / If-Modified-Since) and parses them with [RssParser].
 */
class FeedFetcher(
    private val client: OkHttpClient,
    private val parser: RssParser = RssParser(),
) {
    suspend fun fetch(
        feedUrl: String,
        etag: String? = null,
        lastModified: String? = null,
        maxBytes: Long = MAX_FEED_BYTES,
    ): FeedFetchResult {
        val requestBuilder = Request.Builder()
            .url(feedUrl)
            .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8")
            .header("User-Agent", USER_AGENT)
            .get()
        if (!etag.isNullOrBlank()) requestBuilder.header("If-None-Match", etag)
        if (!lastModified.isNullOrBlank()) requestBuilder.header("If-Modified-Since", lastModified)

        return try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                when {
                    response.code == 304 -> FeedFetchResult.NotModified
                    !response.isSuccessful -> FeedFetchResult.Failure(
                        "Server returned HTTP ${response.code}",
                    )
                    else -> {
                        val body = response.body ?: return FeedFetchResult.Failure("Empty response from the feed")
                        val bytes = body.byteStream().use { stream -> readLimited(stream, maxBytes) }
                        if (bytes == null) {
                            return FeedFetchResult.Failure("Feed is larger than ${maxBytes / 1024 / 1024} MB")
                        }
                        val feed = parser.parse(bytes.inputStream())
                        if (feed.episodes.isEmpty() && feed.title.isNullOrBlank()) {
                            FeedFetchResult.Failure("This URL does not look like a podcast feed")
                        } else {
                            FeedFetchResult.Success(
                                feed = feed,
                                etag = response.header("ETag"),
                                lastModified = response.header("Last-Modified"),
                            )
                        }
                    }
                }
            }
        } catch (e: FeedParseException) {
            FeedFetchResult.Failure(e.message ?: "Could not parse the feed", e)
        } catch (e: IOException) {
            val raw = e.message.orEmpty()
            val message = if (raw.contains("CLEARTEXT", ignoreCase = true)) {
                "This address uses unencrypted http://, which is blocked by the app's network security policy"
            } else {
                "Network error: ${raw.ifBlank { "could not reach the server" }}"
            }
            FeedFetchResult.Failure(message, e)
        } catch (e: IllegalArgumentException) {
            FeedFetchResult.Failure("Invalid feed URL", e)
        } catch (e: RuntimeException) {
            FeedFetchResult.Failure("Could not read the feed: ${e.message ?: "unknown error"}", e)
        }
    }

    /** Reads at most [limit] bytes; returns null when the body exceeds the limit. */
    private fun readLimited(stream: java.io.InputStream, limit: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        const val USER_AGENT = "PodcastFetcher/1.0 (Android)"
        const val MAX_FEED_BYTES = 10L * 1024 * 1024

        /** Timeouts used for feed and search requests; download workers use their own client. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }
}

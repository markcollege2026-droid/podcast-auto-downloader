package com.example.podcastfetcher.data.api

import com.example.podcastfetcher.data.parser.FeedParseException
import com.example.podcastfetcher.data.parser.RssParser
import com.example.podcastfetcher.data.model.ParsedFeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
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
 *
 * [fetch] never throws: every failure, including a malformed URL and a cancellation-free
 * runtime error, comes back as [FeedFetchResult.Failure]. `PodcastRepository.subscribe` and the
 * background check both depend on that, because a thrown exception leaves the Subscribe button
 * disabled in the UI.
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
    ): FeedFetchResult = withContext(Dispatchers.IO) {
        // Building the request can throw IllegalArgumentException for a malformed URL. It is
        // inside the guarded region on purpose: a bad feed URL until now escaped as an exception
        // and left the subscribe flow stuck.
        val request = try {
            val builder = Request.Builder()
                .url(feedUrl)
                .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8")
                .header("User-Agent", USER_AGENT)
                .get()
            if (!etag.isNullOrBlank()) builder.header("If-None-Match", etag)
            if (!lastModified.isNullOrBlank()) builder.header("If-Modified-Since", lastModified)
            builder.build()
        } catch (e: IllegalArgumentException) {
            return@withContext FeedFetchResult.Failure(INVALID_URL, e)
        }

        try {
            client.newCall(request).execute().use { response -> handleResponse(response, maxBytes) }
        } catch (e: CancellationException) {
            // Cancellation is control flow, not a feed error: let the caller's coroutine end.
            throw e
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
            FeedFetchResult.Failure(INVALID_URL, e)
        } catch (e: RuntimeException) {
            FeedFetchResult.Failure("Could not read the feed: ${e.message ?: "unknown error"}", e)
        }
    }

    /** Turns one HTTP exchange into a result. Never throws for a well-formed response. */
    private fun handleResponse(response: Response, maxBytes: Long): FeedFetchResult {
        if (response.code == 304) return FeedFetchResult.NotModified
        if (!response.isSuccessful) {
            return FeedFetchResult.Failure("Server returned HTTP ${response.code}")
        }
        val body = response.body ?: return FeedFetchResult.Failure("Empty response from the feed")
        val bytes = body.byteStream().use { stream -> readLimited(stream, maxBytes) }
            ?: return FeedFetchResult.Failure(tooLargeMessage(maxBytes))
        val feed = parser.parse(bytes.inputStream())
        if (feed.episodes.isEmpty() && feed.title.isNullOrBlank()) {
            return FeedFetchResult.Failure("This URL does not look like a podcast feed")
        }
        return FeedFetchResult.Success(
            feed = feed,
            etag = response.header("ETag"),
            lastModified = response.header("Last-Modified"),
        )
    }

    /**
     * Refusal when the document exceeds [maxBytes]. States the limit is about the feed's XML
     * listing — never about episode audio, which this limit does not measure — and what the
     * publisher can do about it, so the message cannot be read as "the audio file is too big".
     */
    private fun tooLargeMessage(maxBytes: Long): String {
        val limit = if (maxBytes >= 1024 * 1024) "${maxBytes / 1024 / 1024} MB" else "$maxBytes bytes"
        return "Feed is larger than the $limit limit for feed XML. " +
            "This limit does not apply to episode audio files; " +
            "the publisher can shrink the feed by trimming old episode show notes."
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

        /**
         * Cap for one downloaded feed document, counted on the stream OkHttp hands us — which
         * is already gunzipped (OkHttp negotiates gzip transparently), so a compressed response
         * cannot expand past this cap either. [readLimited] aborts the moment the cap is
         * crossed, so at most cap + one 16 KB read is ever buffered; [Content-Length] is never
         * consulted, so a missing or lying header cannot bypass the cap.
         *
         * 32 MB replaces the original 10 MB, which refused legitimate subscriptions: real
         * podcast feeds are documented at 24-27 MB (thousands of episodes carrying full show
         * notes) and are served fine by podcast apps. The whole document is buffered before
         * parsing on purpose — the parser must see a complete document or none at all, because
         * a truncated baseline would let pre-existing episodes reappear as NEW on later checks.
         * 32 MB still fits standard app heaps (128-256 MB, the app does not set largeHeap)
         * alongside normal app state, while parse cost stays bounded by the parser's existing
         * 1000-episode cap.
         */
        const val MAX_FEED_BYTES = 32L * 1024 * 1024
        const val INVALID_URL = "Enter a valid http:// or https:// RSS feed URL"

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

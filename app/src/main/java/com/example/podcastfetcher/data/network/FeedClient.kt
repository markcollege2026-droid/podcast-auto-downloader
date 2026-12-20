package com.example.podcastfetcher.data.network

import com.example.podcastfetcher.data.feed.RssParser
import com.example.podcastfetcher.domain.model.FeedFetchResult
import kotlinx.coroutines.Dispatchers
import java.io.IOException
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Fetches the feed with conditional headers (ETag / Last-Modified). */
class FeedClient(private val http: OkHttpClient) {

    /**
     * Returns [FeedFetchResult.NotModified] on HTTP 304. Network failures are thrown as
     * IOException; parse failures as [com.example.podcastfetcher.data.feed.FeedParseException].
     */
    suspend fun fetch(url: String, etag: String?, lastModified: String?): FeedFetchResult =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/rss+xml, application/xml;q=0.9, */*;q=0.8")
                .apply {
                    etag?.let { header("If-None-Match", it) }
                    lastModified?.let { header("If-Modified-Since", it) }
                }
                .build()

            http.newCall(request).execute().use { response ->
                when {
                    response.code == 304 -> FeedFetchResult.NotModified
                    !response.isSuccessful -> FeedFetchResult.Failed(
                        message = "Feed returned HTTP ${response.code}",
                        retryable = response.code == 429 || response.code >= 500,
                    )
                    else -> {
                        val body = response.body ?: throw IOException("Empty feed response")
                        val feed = body.byteStream().use { RssParser.parse(it) }
                        FeedFetchResult.Fetched(
                            feed = feed,
                            etag = response.header("ETag"),
                            lastModified = response.header("Last-Modified"),
                        )
                    }
                }
            }
        }
}

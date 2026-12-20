package com.example.podcastfetcher.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Streams an episode to a partial file in chunks. Resumes with `Range` when the partial file
 * already exists. Redirects are followed by OkHttp. The caller renames/publishes the result.
 */
class EpisodeDownloader(private val http: OkHttpClient) {

    /**
     * Downloads [url] into [partial] (appending if a partial file exists and the server
     * honours Range). [onProgress] receives (bytesDone, totalBytesOrNull).
     * Returns [partial] once the full body has been written.
     */
    suspend fun download(
        url: String,
        partial: File,
        onProgress: (Long, Long?) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        partial.parentFile?.mkdirs()
        val existing = if (partial.exists()) partial.length() else 0L

        val request = Request.Builder()
            .url(url)
            .apply { if (existing > 0) header("Range", "bytes=$existing-") }
            .build()

        http.newCall(request).execute().use { response ->
            if (response.code == 416 && existing > 0) {
                // Our partial file is no longer valid for this URL; start over.
                response.close()
                partial.delete()
                return@withContext download(url, partial, onProgress)
            }
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} while downloading episode")
            }

            val resumed = response.code == 206 && existing > 0
            val start = if (resumed) existing else 0L
            val body = response.body ?: throw IOException("Empty response body")
            val total: Long? = if (resumed) {
                contentRangeTotal(response.header("Content-Range"))
                    ?: body.contentLength().takeIf { it >= 0 }?.let { it + start }
            } else {
                body.contentLength().takeIf { it > 0 }
            }

            FileOutputStream(partial, resumed).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(CHUNK_SIZE)
                    var written = start
                    onProgress(written, total)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        written += read
                        onProgress(written, total)
                    }
                    if (total != null && written < total) {
                        throw IOException("Connection ended early ($written of $total bytes); will resume")
                    }
                }
            }
            partial
        }
    }

    private fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()

    private companion object {
        const val CHUNK_SIZE = 64 * 1024
    }
}

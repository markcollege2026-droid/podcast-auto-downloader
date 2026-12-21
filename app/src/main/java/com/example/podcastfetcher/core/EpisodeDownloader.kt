package com.example.podcastfetcher.core

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/** Thrown when a download cannot be completed; the message is shown to the user. */
class DownloadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Streams an episode to a temp file.
 *
 *  - resumes with an HTTP Range request when a partial temp file is already on disk
 *  - follows redirects (OkHttp default)
 *  - verifies the received byte count against Content-Length / Content-Range when the server
 *    sent one, so a truncated transfer is reported as a failure instead of a corrupt file
 */
class EpisodeDownloader(
    private val client: OkHttpClient = defaultClient(),
) {
    /**
     * @param onProgress called with (bytesOnDisk, totalBytesOrMinusOne) as data arrives
     * @throws DownloadException on any failure (network, HTTP status, size mismatch)
     */
    fun download(
        url: String,
        tempFile: File,
        expectedBytes: Long?,
        onProgress: (Long, Long) -> Unit,
        /**
         * Polled between reads and before every attempt. Blocking socket reads do not react
         * to thread interruption, so the only way to actually stop a transfer is to stop
         * asking for more bytes — the caller (the download worker) ties this to its job.
         */
        isCancelled: () -> Boolean = { false },
    ) {
        tempFile.parentFile?.mkdirs()
        var existing = if (tempFile.exists()) tempFile.length() else 0L
        // A stale .part that is already the full expected size is restarted from scratch.
        if (expectedBytes != null && expectedBytes > 0 && existing >= expectedBytes) {
            tempFile.delete()
            existing = 0L
        }
        var attempt = 0
        var lastError: String? = null
        while (attempt < MAX_ATTEMPTS) {
            if (isCancelled()) {
                lastError = CANCELLED
                break
            }
            attempt++
            try {
                val (bytes, total) = streamOnce(url, tempFile, existing, onProgress, isCancelled)
                if (expectedBytes != null && expectedBytes > 0 && bytes != expectedBytes) {
                    // Server or feed disagreed on the size: fail with a clear reason.
                    throw DownloadException(
                        "Incomplete file: got $bytes of $expectedBytes bytes",
                    )
                }
                if (total > 0 && bytes != total) {
                    throw DownloadException("Incomplete file: got $bytes of $total bytes")
                }
                return
            } catch (e: DownloadException) {
                lastError = e.message ?: "Download failed"
                // A cancelled transfer must not be retried: it is not a network failure.
                if (isCancelled()) break
                // Only retry once if the partial file grew during this attempt (flaky network).
                val nowLength = if (tempFile.exists()) tempFile.length() else 0L
                existing = nowLength
                if (attempt >= MAX_ATTEMPTS || nowLength == 0L) break
            } catch (e: IOException) {
                lastError = e.message ?: "Network error"
                if (isCancelled()) break
                val nowLength = if (tempFile.exists()) tempFile.length() else 0L
                existing = nowLength
                if (attempt >= MAX_ATTEMPTS || nowLength == 0L) break
            }
        }
        throw DownloadException(lastError ?: "Download failed")
    }

    /** One HTTP exchange. Returns (bytes now on disk, total expected or -1). */
    private fun streamOnce(
        url: String,
        tempFile: File,
        existing: Long,
        onProgress: (Long, Long) -> Unit,
        isCancelled: () -> Boolean,
    ): Pair<Long, Long> {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", FeedFetcherUserAgent)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity") // so Content-Length matches the byte count
            .get()
        if (existing > 0) builder.header("Range", "bytes=$existing-")

        client.newCall(builder.build()).execute().use { response ->
            val code = response.code
            val body = response.body ?: throw DownloadException("Empty response from the server")
            val append: Boolean
            val total: Long
            when {
                code == 206 -> {
                    // Partial content: the offset of the appended bytes must be proven before
                    // the file is touched. A Range request was sent whenever existing > 0, so
                    // a missing or unparseable Content-Range leaves us blind — appending
                    // anyway could stitch bytes onto the wrong offset and silently corrupt
                    // the episode.
                    val contentRange = response.header("Content-Range")
                    val start = parseContentRangeStart(contentRange)
                    if (start == null) {
                        if (existing > 0) {
                            tempFile.delete()
                            throw DownloadException("Server answered 206 without a valid Content-Range")
                        }
                    } else if (start != existing) {
                        tempFile.delete()
                        throw DownloadException("Server resumed at the wrong offset")
                    }
                    append = true
                    total = parseContentRangeTotal(contentRange)?.takeIf { it > 0 }
                        ?: (existing + body.contentLength()).takeIf { it > 0 }
                        ?: -1L
                }
                code == 200 -> {
                    append = false
                    total = body.contentLength().takeIf { it > 0 } ?: -1L
                }
                code == 416 -> {
                    // Range not satisfiable: the partial file is useless, start over next time.
                    tempFile.delete()
                    throw DownloadException("Server rejected the resume request")
                }
                code in 400..499 -> throw DownloadException("Server returned HTTP $code")
                code in 500..599 -> throw DownloadException("Server error (HTTP $code)")
                else -> throw DownloadException("Unexpected response (HTTP $code)")
            }

            var written = if (append && tempFile.exists()) tempFile.length() else 0L
            if (!append) {
                tempFile.delete()
                written = 0L
            }
            onProgress(written, total)
            try {
                val sink = FileOutputStream(tempFile, append)
                sink.use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var lastReported = 0L
                        while (true) {
                            if (isCancelled()) throw DownloadException(CANCELLED)
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            if (written - lastReported >= PROGRESS_STEP_BYTES) {
                                lastReported = written
                                onProgress(written, total)
                            }
                        }
                        output.flush()
                    }
                }
            } catch (e: IOException) {
                throw DownloadException("Connection lost after $written bytes", e)
            }
            onProgress(written, total)
            return written to total
        }
    }

    companion object {
        private const val MAX_ATTEMPTS = 3
        const val CANCELLED = "Download cancelled"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 256L * 1024
        private const val FeedFetcherUserAgent = "PodcastFetcher/1.0 (Android)"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()

        /** "bytes 100-200/1000" -> 100 */
        fun parseContentRangeStart(header: String?): Long? {
            val range = header?.substringAfter("bytes", "")?.trim()?.substringBefore('/') ?: return null
            return range.substringBefore('-').trim().toLongOrNull()
        }

        /** "bytes 100-200/1000" -> 1000 */
        fun parseContentRangeTotal(header: String?): Long? {
            val total = header?.substringAfter('/', "")?.trim() ?: return null
            if (total.isEmpty() || total == "*") return null
            return total.toLongOrNull()
        }
    }
}

/** Reads a file's length safely; returns 0 when it does not exist. */
internal fun fileLength(file: File?): Long = file?.takeIf { it.exists() }?.length() ?: 0L

/** Truncates a partial file to exactly [bytes] (used when a resume offset is wrong). */
internal fun truncateTo(file: File, bytes: Long) {
    if (!file.exists()) return
    runCatching { RandomAccessFile(file, "rw").use { it.setLength(bytes) } }
}

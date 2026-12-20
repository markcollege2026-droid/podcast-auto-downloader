package com.example.podcastfetcher.domain

import java.net.URI

/** Pure helpers for naming downloaded files. */
object FileNames {
    private val INVALID_CHARS = Regex("""[\\/:*?"<>|\x00-\x1F]""")
    private val WHITESPACE = Regex("""\s+""")
    private val KNOWN_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac")

    private val MIME_TO_EXTENSION = mapOf(
        "audio/mpeg" to "mp3",
        "audio/mp3" to "mp3",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/ogg" to "ogg",
        "audio/opus" to "opus",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "audio/flac" to "flac",
        "audio/x-flac" to "flac",
    )

    private val EXTENSION_TO_MIME = mapOf(
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/opus",
        "wav" to "audio/wav",
        "flac" to "audio/flac",
    )

    /** Makes [raw] safe as a file name on Android/FAT/ext4 and keeps it readable. */
    fun sanitize(raw: String, maxLength: Int = 120): String {
        val cleaned = raw
            .replace(INVALID_CHARS, "_")
            .replace(WHITESPACE, " ")
            .trim()
            .trim('.')
            .trim()
        if (cleaned.isEmpty()) return "episode"
        return if (cleaned.length > maxLength) cleaned.take(maxLength).trimEnd() else cleaned
    }

    /**
     * Extension for an episode: from the URL path if it is a known audio extension,
     * otherwise from the enclosure MIME type, otherwise "mp3".
     */
    fun extensionFor(url: String, mimeType: String?): String {
        urlExtension(url)?.let { return it }
        val fromMime = mimeType?.substringBefore(';')?.trim()?.lowercase()?.let { MIME_TO_EXTENSION[it] }
        return fromMime ?: "mp3"
    }

    fun episodeFileName(title: String, extension: String): String = "${sanitize(title)}.$extension"

    fun mimeTypeForExtension(extension: String): String = EXTENSION_TO_MIME[extension] ?: "audio/mpeg"

    private fun urlExtension(url: String): String? {
        val path = runCatching { URI(url).path }.getOrNull() ?: url.substringBefore('?')
        val extension = path.substringAfterLast('/', "").substringAfterLast('.', "").lowercase()
        return extension.takeIf { it in KNOWN_EXTENSIONS }
    }
}

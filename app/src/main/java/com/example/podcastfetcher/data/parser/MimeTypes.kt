package com.example.podcastfetcher.data.parser

import java.util.Locale

/** Small helpers around audio MIME types and file extensions. */
object MimeTypes {
    const val DEFAULT_AUDIO = "audio/mpeg"

    /** Guesses the MIME type from a URL's file extension; defaults to audio/mpeg. */
    fun guessFromUrl(url: String?): String {
        val path = url?.substringBefore('?')?.substringBefore('#') ?: return DEFAULT_AUDIO
        return when (path.substringAfterLast('.', "").lowercase(Locale.US)) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "3gp" -> "audio/3gpp"
            else -> DEFAULT_AUDIO
        }
    }

    /** Normalises whatever the feed declared into something the Android share sheet accepts. */
    fun sanitize(declared: String?, url: String?): String {
        val candidate = declared?.trim()?.lowercase(Locale.US)?.substringBefore(';')
        if (!candidate.isNullOrEmpty() && candidate.contains('/')) {
            if (candidate.startsWith("audio/")) return candidate
            // Some feeds declare "application/octet-stream" or "video/mp4" for audio files.
            if (candidate == "application/octet-stream" || candidate == "binary/octet-stream") {
                return guessFromUrl(url)
            }
            if (candidate.startsWith("video/")) return candidate
            return guessFromUrl(url)
        }
        return guessFromUrl(url)
    }

    /** File extension (without dot) for a MIME type or URL. */
    fun extensionFor(mimeType: String?, url: String?): String {
        val type = sanitize(mimeType, url)
        return when (type) {
            "audio/mpeg" -> "mp3"
            "audio/mp4" -> "m4a"
            "audio/aac" -> "aac"
            "audio/ogg" -> "ogg"
            "audio/opus" -> "opus"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/flac" -> "flac"
            "audio/3gpp" -> "3gp"
            else -> {
                val fromUrl = url?.substringBefore('?')?.substringAfterLast('.', "")
                    ?.lowercase(Locale.US)
                    ?.takeIf { it.length in 2..4 && it.all { c -> c.isLetterOrDigit() } }
                fromUrl ?: "mp3"
            }
        }
    }
}

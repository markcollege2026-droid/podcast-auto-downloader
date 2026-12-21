package com.example.podcastfetcher.data.parser

import android.util.Xml
import com.example.podcastfetcher.data.model.ParsedEpisode
import com.example.podcastfetcher.data.model.ParsedFeed
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoField
import java.util.Locale

/** Thrown when a document is not a usable podcast feed. Carries a user-presentable message. */
class FeedParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Streaming RSS 2.0 / Atom parser built on [XmlPullParser].
 *
 * Tolerant by design: a malformed item is skipped rather than failing the whole feed, and a
 * missing <guid> falls back to a deterministic synthetic identifier derived from the enclosure URL
 * or the episode title so that the baseline/seen logic keeps working.
 */
class RssParser(
    private val maxEpisodes: Int = 1000,
    /**
     * Factory for the pull parser. Defaults to [android.util.Xml]; unit tests inject a plain
     * org.xmlpull.v1 implementation because android.util.Xml is a stub on the JVM.
     */
    private val parserFactory: () -> XmlPullParser = { Xml.newPullParser() },
) {

    fun parse(input: InputStream): ParsedFeed = parseInternal { parserFactory().apply { setInput(input, null) } }

    fun parse(xml: String): ParsedFeed = parseInternal {
        parserFactory().apply { setInput(StringReader(xml)) }
    }

    private inline fun parseInternal(factory: () -> XmlPullParser): ParsedFeed {
        val parser = try {
            factory()
        } catch (e: XmlPullParserException) {
            throw FeedParseException("Not a valid XML document", e)
        }

        val builder = FeedBuilder()
        var eventType = try {
            parser.eventType
        } catch (e: Exception) {
            throw FeedParseException("Not a valid XML document", e)
        }

        var rootSeen = false
        var itemDepth = -1
        var currentItem: EpisodeBuilder? = null

        try {
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val fullName = parser.name ?: ""
                        val name = fullName.substringAfterLast(':')
                        if (!rootSeen) {
                            rootSeen = true
                            when (name) {
                                "rss", "feed", "RDF" -> builder.rootSeen(name)
                                else -> throw FeedParseException("Unsupported document root <$name>")
                            }
                        }
                        val item = currentItem
                        if (item == null && (name == "item" || name == "entry")) {
                            // Opening tag of an episode: start collecting, nothing to read yet.
                            itemDepth = parser.depth
                            currentItem = EpisodeBuilder()
                        } else if (item != null) {
                            handleItemTag(parser, fullName, name, item)
                        } else {
                            handleChannelTag(parser, fullName, name, builder)
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        val name = (parser.name ?: "").substringAfterLast(':')
                        if (currentItem != null && (name == "item" || name == "entry") &&
                            parser.depth == itemDepth
                        ) {
                            val built = currentItem.build(builder.channelTitle)
                            if (built != null) builder.episodes.add(built)
                            currentItem = null
                            itemDepth = -1
                            if (builder.episodes.size >= maxEpisodes) break
                        }
                    }
                }
                eventType = parser.next()
            }
        } catch (e: XmlPullParserException) {
            // Malformed XML: keep whatever we parsed so far if it is usable, otherwise fail.
            if (!builder.hasUsableFeed()) {
                throw FeedParseException("Malformed feed XML: ${e.message ?: "parse error"}", e)
            }
        } catch (e: IOException) {
            if (!builder.hasUsableFeed()) {
                throw FeedParseException("Could not read feed: ${e.message ?: "I/O error"}", e)
            }
        } catch (e: RuntimeException) {
            // XmlPullParser can throw unchecked exceptions on very broken input.
            if (!builder.hasUsableFeed()) {
                throw FeedParseException("Malformed feed XML", e)
            }
        }

        if (!builder.hasUsableFeed()) {
            throw FeedParseException("Not a podcast feed")
        }

        return ParsedFeed(
            title = builder.channelTitle?.trim()?.takeIf { it.isNotEmpty() },
            author = builder.channelAuthor?.trim()?.takeIf { it.isNotEmpty() },
            artworkUrl = builder.channelArtwork?.trim()?.takeIf { it.isNotEmpty() },
            link = builder.channelLink?.trim()?.takeIf { it.isNotEmpty() },
            episodes = builder.episodes.toList(),
        )
    }

    private fun handleChannelTag(
        parser: XmlPullParser,
        fullName: String,
        localName: String,
        builder: FeedBuilder,
    ) {
        when {
            fullName.equals("itunes:image", ignoreCase = true) -> {
                // <itunes:image href="…"/>
                if (builder.channelArtwork == null) builder.channelArtwork = parser.getAttributeValue(null, "href")
            }
            localName == "title" -> if (builder.channelTitle == null) builder.channelTitle = readText(parser)?.trim()
            localName == "link" -> {
                val rel = parser.getAttributeValue(null, "rel")
                val href = parser.getAttributeValue(null, "href")
                when {
                    href != null && (rel == null || rel == "alternate") && builder.channelLink == null ->
                        builder.channelLink = href.trim()
                    href == null && builder.channelLink == null -> builder.channelLink = readText(parser)?.trim()
                }
            }
            localName == "image" -> {
                // RSS <image><url>…</url></image> or (Atom) <image href="…"/>
                val href = parser.getAttributeValue(null, "href")
                if (href != null) {
                    if (builder.channelArtwork == null) builder.channelArtwork = href.trim()
                } else {
                    val url = readChildText(parser, "url")
                    if (!url.isNullOrBlank() && builder.channelArtwork == null) builder.channelArtwork = url
                }
            }
            localName == "logo" || localName == "icon" ->
                if (builder.channelArtwork == null) builder.channelArtwork = readText(parser)?.trim()
            localName == "author" || localName == "managingEditor" ->
                if (builder.channelAuthor == null) {
                    builder.channelAuthor = readText(parser)?.trim()?.takeIf { it.isNotEmpty() }
                }
            localName == "name" ->
                if (builder.channelAuthor == null) {
                    // Atom <author><name>…</name></author>
                    builder.channelAuthor = readText(parser)?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    skip(parser)
                }
            // Structural wrappers: keep walking into them instead of skipping their content.
            localName == "channel" || localName == "rss" || localName == "feed" || localName == "RDF" ->
                Unit
            else -> skip(parser)
        }
    }

    private fun handleItemTag(
        parser: XmlPullParser,
        fullName: String,
        localName: String,
        item: EpisodeBuilder,
    ) {
        when {
            localName == "title" -> if (item.title == null) item.title = readText(parser)?.trim() else skip(parser)
            localName == "guid" || localName == "id" -> {
                val text = readText(parser)?.trim()
                if (!text.isNullOrEmpty() && item.guid == null) item.guid = text
            }
            localName == "enclosure" -> {
                val url = parser.getAttributeValue(null, "url")
                if (!url.isNullOrBlank()) {
                    item.enclosureUrl = url.trim()
                    item.enclosureType = parser.getAttributeValue(null, "type")
                    item.enclosureLength = parser.getAttributeValue(null, "length")?.trim()?.toLongOrNull()
                }
                // Consume the element: without this the parser keeps walking into the enclosure's
                // body, and any markup a feed nests there (or text it wraps) is mistaken for an
                // item field — a nested <guid> used to overwrite the real one.
                skip(parser)
            }
            localName == "link" -> {
                val rel = parser.getAttributeValue(null, "rel")
                val href = parser.getAttributeValue(null, "href")
                if (href != null) {
                    // Atom: rel="enclosure" is the audio, rel="alternate" the web page.
                    if (rel == "enclosure") {
                        if (item.enclosureUrl == null) {
                            item.enclosureUrl = href.trim()
                            item.enclosureType = parser.getAttributeValue(null, "type")
                        }
                    } else if (item.link == null) {
                        item.link = href.trim()
                    }
                } else if (item.link == null) {
                    item.link = readText(parser)?.trim()
                }
            }
            localName == "content" && fullName.contains(':') -> {
                // Media RSS <media:content url="…" type="audio/mpeg"/> carries the audio
                // when a feed has no <enclosure>.
                val url = parser.getAttributeValue(null, "url")
                val type = parser.getAttributeValue(null, "type")
                val medium = parser.getAttributeValue(null, "medium")
                val isAudio = medium == "audio" ||
                    (type != null && type.startsWith("audio/")) ||
                    (type == null && medium == null && looksLikeAudio(url.orEmpty()))
                if (url != null && item.enclosureUrl == null && isAudio) {
                    item.enclosureUrl = url.trim()
                    item.enclosureType = type
                    item.enclosureLength =
                        parser.getAttributeValue(null, "fileSize")?.trim()?.toLongOrNull()
                }
                skip(parser)
            }
            localName == "duration" -> item.duration = readText(parser)?.trim()
            localName == "pubDate" || localName == "published" || localName == "updated" ->
                if (item.pubDateRaw == null) item.pubDateRaw = readText(parser)?.trim()
            localName == "description" || localName == "summary" || localName == "encoded" ->
                if (item.description == null) item.description = readText(parser)?.trim()
            fullName.equals("itunes:image", ignoreCase = true) -> {
                val href = parser.getAttributeValue(null, "href")
                if (!href.isNullOrBlank() && item.artworkUrl == null) item.artworkUrl = href.trim()
            }
            localName == "image" -> {
                val href = parser.getAttributeValue(null, "href")
                if (href != null) {
                    if (item.artworkUrl == null) item.artworkUrl = href.trim()
                } else {
                    val url = readChildText(parser, "url")
                    if (!url.isNullOrBlank() && item.artworkUrl == null) item.artworkUrl = url
                }
            }
            else -> skip(parser)
        }
    }

    private fun looksLikeAudio(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return AUDIO_EXTENSIONS.any { lower.contains(it) }
    }

    /** Reads text content of the element the parser is currently on, consuming its end tag. */
    private fun readText(parser: XmlPullParser): String? {
        val name = parser.name
        val outerDepth = parser.depth
        val sb = StringBuilder()
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> sb.append(parser.text ?: "")
                XmlPullParser.START_TAG -> sb.append(parser.text ?: "") // tail text is appended later
                XmlPullParser.END_TAG -> if (parser.name == name && parser.depth == outerDepth) {
                    return sb.toString()
                }
                XmlPullParser.END_DOCUMENT -> return sb.toString()
            }
            event = parser.next()
        }
        return sb.toString()
    }

    /** Skips the element the parser is currently on, including its whole subtree. */
    private fun skip(parser: XmlPullParser) {
        val target = parser.name
        val outerDepth = parser.depth
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.name == target && parser.depth == outerDepth) {
                return
            }
            event = parser.next()
        }
    }

    /** Inside an <image> element, reads the text of the matching child tag. */
    private fun readChildText(parser: XmlPullParser, childTag: String): String? {
        val outerDepth = parser.depth
        var event = parser.next()
        var result: String? = null
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && (parser.name ?: "").substringAfterLast(':') == childTag) {
                result = readText(parser)?.trim()
                if (result != null) return result
            } else if (event == XmlPullParser.END_TAG && parser.depth == outerDepth) {
                return result
            }
            event = parser.next()
        }
        return result
    }

    private class FeedBuilder {
        var channelTitle: String? = null
        var channelAuthor: String? = null
        var channelArtwork: String? = null
        var channelLink: String? = null
        var root: String? = null
        val episodes = mutableListOf<ParsedEpisode>()

        fun rootSeen(name: String) {
            root = name
        }

        fun hasUsableFeed(): Boolean = root != null && !channelTitle.isNullOrBlank()
    }

    private inner class EpisodeBuilder {
        var guid: String? = null
        var title: String? = null
        var description: String? = null
        var pubDateRaw: String? = null
        var enclosureUrl: String? = null
        var enclosureType: String? = null
        var enclosureLength: Long? = null
        var duration: String? = null
        var artworkUrl: String? = null
        var link: String? = null

        fun build(channelTitle: String?): ParsedEpisode? {
            val audio = enclosureUrl?.trim()?.takeIf { it.isNotEmpty() }
            val rawTitle = title?.trim()?.takeIf { it.isNotEmpty() }
                ?: audio?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
                ?: return null // nothing to identify the episode with
            val pubDate = FeedDateParser.parse(pubDateRaw)
            val explicitGuid = guid?.trim()?.takeIf { it.isNotEmpty() }
            val effectiveGuid = explicitGuid ?: syntheticGuid(audio, rawTitle, pubDate, channelTitle)
            return ParsedEpisode(
                guid = effectiveGuid,
                guidIsSynthetic = explicitGuid == null,
                title = rawTitle,
                description = description?.takeIf { it.isNotBlank() },
                pubDate = pubDate,
                audioUrl = audio,
                mimeType = enclosureType?.trim()?.takeIf { it.isNotEmpty() }
                    ?: audio?.let { MimeTypes.guessFromUrl(it) },
                sizeBytes = enclosureLength?.takeIf { it > 0 },
                durationSec = parseDuration(duration),
                artworkUrl = artworkUrl,
                link = link,
            )
        }
    }

    private fun syntheticGuid(
        audioUrl: String?,
        title: String,
        pubDate: Long?,
        channelTitle: String?,
    ): String {
        val basis = audioUrl ?: "${channelTitle.orEmpty()}|$title|${pubDate ?: 0L}"
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(basis.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "synthetic:$digest"
    }

    companion object {
        private val AUDIO_EXTENSIONS = listOf(".mp3", ".m4a", ".aac", ".ogg", ".opus", ".wav", ".flac")

        /** Parses itunes:duration, which may be "3600", "12:34" or "01:02:03". */
        fun parseDuration(raw: String?): Long? {
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (text.all { it.isDigit() }) return text.toLongOrNull()
            val parts = text.split(":").map { it.trim() }
            if (parts.any { it.isEmpty() || !it.all { c -> c.isDigit() } || parts.size > 3 }) return null
            return when (parts.size) {
                1 -> parts[0].toLongOrNull()
                2 -> parts[0].toLongOrNull()?.times(60)?.plus(parts[1].toLongOrNull() ?: return null)
                3 -> parts[0].toLongOrNull()?.times(3600)
                    ?.plus((parts[1].toLongOrNull() ?: return null) * 60)
                    ?.plus(parts[2].toLongOrNull() ?: return null)
                else -> null
            }
        }
    }
}

/**
 * Best-effort RFC-822 / ISO-8601 date parsing with no Android dependencies.
 *
 * RFC-822 allows a single-digit day and hour ("Wed, 9 Dec 2026 9:45:00 +0000"), and many real
 * feeds use them. A pattern with a literal "dd" rejects those values outright, which would make
 * the episode look undated (and therefore "new"); "d"/"H" accept both one and two digits.
 */
object FeedDateParser {
    private val zoneFormats = listOf(
        "EEE, d MMM yyyy H:mm:ss zzz",
        "EEE, d MMM yyyy H:mm:ss Z",
        "EEE, d MMM yyyy H:mm zzz",
        "EEE, d MMM yyyy H:mm Z",
        "d MMM yyyy H:mm:ss zzz",
        "d MMM yyyy H:mm:ss Z",
        "EEE, d MMM yy H:mm:ss zzz",
        "EEE, d MMM yy H:mm:ss Z",
        "EEE, d MMM yyyy H:mm:ss",
        "d MMM yyyy H:mm:ss",
        "EEE, d MMM yyyy",
        "d MMM yyyy",
    )

    /** Returns epoch millis, or null when the value cannot be understood. */
    fun parse(raw: String?, zone: ZoneOffset = ZoneOffset.UTC): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // ISO-8601 first (Atom, itunes)
        try {
            return OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            // fall through
        }
        try {
            return Instant.parse(text).toEpochMilli()
        } catch (_: DateTimeParseException) {
            // fall through
        }
        try {
            return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(zone).toEpochMilli()
        } catch (_: DateTimeParseException) {
            // fall through
        }
        try {
            return LocalDate.parse(text).atStartOfDay().toInstant(zone).toEpochMilli()
        } catch (_: DateTimeParseException) {
            // fall through
        }
        for (pattern in zoneFormats) {
            try {
                val formatter = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
                val parsed = formatter.parse(text)
                // A pattern with an offset yields an OffsetDateTime; one with a zone name
                // yields a ZonedDateTime; a local date-time has no offset; a date-only value
                // has no time at all. Try each shape rather than assuming one.
                return when {
                    parsed.isSupported(ChronoField.OFFSET_SECONDS) ->
                        OffsetDateTime.from(parsed).toInstant().toEpochMilli()
                    parsed.isSupported(ChronoField.INSTANT_SECONDS) ->
                        Instant.from(parsed).toEpochMilli()
                    parsed.isSupported(ChronoField.HOUR_OF_DAY) ->
                        LocalDateTime.from(parsed).toInstant(zone).toEpochMilli()
                    else -> LocalDate.from(parsed).atStartOfDay().toInstant(zone).toEpochMilli()
                }
            } catch (_: DateTimeParseException) {
                // try next
            } catch (_: RuntimeException) {
                // try next
            }
        }
        return null
    }
}

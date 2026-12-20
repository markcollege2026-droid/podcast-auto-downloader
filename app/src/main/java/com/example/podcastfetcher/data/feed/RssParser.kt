package com.example.podcastfetcher.data.feed

import com.example.podcastfetcher.domain.model.FeedItem
import com.example.podcastfetcher.domain.model.ParsedFeed
import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.InputStream
import java.io.Reader
import java.io.StringReader
import java.net.URI
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale

/** The document is not usable at all (broken XML or not an RSS feed). */
class FeedParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Streaming RSS 2.0 parser built on XmlPullParser.
 *
 * - Namespace-unaware on purpose: feeds often use undeclared prefixes such as itunes:,
 *   so tags are matched by their qualified name.
 * - Items without a usable http(s) audio enclosure are skipped.
 * - GUID falls back to <link>, then to the enclosure URL.
 * - Bad individual fields (dates, lengths, missing titles) are tolerated.
 * - Broken XML throws [FeedParseException].
 */
object RssParser {
    private val ROOT_ELEMENTS = setOf("rss", "rdf:RDF")
    private val WRAPPERS = setOf("rss", "rdf:RDF", "channel")
    private val ITEM_PARENTS = setOf("channel", "rdf:RDF")
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac")

    fun parse(input: InputStream): ParsedFeed = parseWith { it.setInput(input, null) }

    fun parse(text: String): ParsedFeed = parseWith { it.setInput(StringReader(text) as Reader) }

    private fun parseWith(configure: (XmlPullParser) -> Unit): ParsedFeed {
        val parser = KXmlParser()
        try {
            configure(parser)
            return readFeed(parser)
        } catch (e: XmlPullParserException) {
            throw FeedParseException("Malformed feed XML: ${e.message}", e)
        }
    }

    private fun readFeed(p: XmlPullParser): ParsedFeed {
        val stack = ArrayDeque<String>()
        var rootSeen = false
        var channelTitle: String? = null
        var itunesTitle: String? = null
        val items = mutableListOf<FeedItem>()

        var event = p.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = p.name
                    val parent = stack.peekLast()
                    when {
                        name in WRAPPERS -> {
                            if (name in ROOT_ELEMENTS) rootSeen = true
                            stack.addLast(name)
                        }
                        parent == "channel" && name == "title" && channelTitle == null ->
                            channelTitle = readText(p)
                        parent == "channel" && name == "itunes:title" && itunesTitle == null ->
                            itunesTitle = readText(p)
                        parent in ITEM_PARENTS && name == "item" ->
                            parseItem(p)?.let { items += it }
                        else -> skipElement(p)
                    }
                }
                XmlPullParser.END_TAG -> stack.pollLast()
            }
            event = p.next()
        }

        if (!rootSeen) throw FeedParseException("Not an RSS feed: missing <rss> or <rdf:RDF> root")
        return ParsedFeed(title = channelTitle ?: itunesTitle, items = items)
    }

    /** Called right after the <item> start tag; returns when the matching end tag is consumed. */
    private fun parseItem(p: XmlPullParser): FeedItem? {
        var guid: String? = null
        var title: String? = null
        var itunesTitle: String? = null
        var link: String? = null
        var pubDate: String? = null
        val enclosures = mutableListOf<Enclosure>()

        while (true) {
            when (p.next()) {
                XmlPullParser.START_TAG -> {
                    when (p.name) {
                        "guid" -> guid = readText(p)
                        "title" -> title = readText(p)
                        "itunes:title" -> itunesTitle = readText(p)
                        "link" -> link = readText(p)
                        "pubDate" -> pubDate = readText(p)
                        "enclosure" -> {
                            enclosures += Enclosure(
                                url = p.getAttributeValue(null, "url"),
                                type = p.getAttributeValue(null, "type"),
                                length = p.getAttributeValue(null, "length")
                                    ?.trim()?.toLongOrNull()?.takeIf { it > 0 },
                            )
                            skipElement(p)
                        }
                        else -> skipElement(p)
                    }
                }
                XmlPullParser.END_TAG -> break
                XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("Unexpected end of document inside <item>")
            }
        }

        val enclosure = enclosures.firstOrNull { e ->
            val url = e.url?.trim()
            url != null && isHttpUrl(url) && isAudio(e.type, url)
        } ?: return null
        val url = enclosure.url!!.trim()

        val resolvedGuid = guid.clean() ?: link.clean() ?: url
        val resolvedTitle = title.clean() ?: itunesTitle.clean() ?: "Untitled episode"
        return FeedItem(
            guid = resolvedGuid,
            title = resolvedTitle,
            link = link.clean(),
            pubDateMillis = parseDate(pubDate),
            enclosureUrl = url,
            enclosureType = enclosure.type.clean(),
            enclosureLength = enclosure.length,
        )
    }

    private data class Enclosure(val url: String?, val type: String?, val length: Long?)

    /** Reads character data up to the matching end tag, ignoring nested markup. */
    private fun readText(p: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 0
        while (true) {
            when (p.next()) {
                XmlPullParser.TEXT -> sb.append(p.text)
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> {
                    if (depth == 0) return sb.toString().trim()
                    depth--
                }
                XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("Unexpected end of document")
            }
        }
    }

    /** Skips the element whose start tag was just consumed, including its children. */
    private fun skipElement(p: XmlPullParser) {
        var depth = 0
        while (true) {
            when (p.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> {
                    if (depth == 0) return
                    depth--
                }
                XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("Unexpected end of document")
            }
        }
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun isAudio(type: String?, url: String): Boolean {
        val mime = type?.trim()?.lowercase().orEmpty()
        if (mime.startsWith("audio/")) return true
        if (mime.isEmpty() || mime == "application/octet-stream") {
            return extensionOf(url) in AUDIO_EXTENSIONS
        }
        return false
    }

    private fun extensionOf(url: String): String {
        val path = runCatching { URI(url).path }.getOrNull() ?: url.substringBefore('?')
        return path.substringAfterLast('/', "").substringAfterLast('.', "").lowercase()
    }

    /** RFC 822/1123 dates as used by RSS, with ISO-8601 and a lenient fallback. Null when unparseable. */
    internal fun parseDate(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }
            .recoverCatching {
                // Some feeds carry a wrong weekday, which RFC 1123 parsing rejects; ignore it.
                val withoutWeekday = text.substringAfter(',', text).trim()
                ZonedDateTime.parse(
                    withoutWeekday,
                    DateTimeFormatter.ofPattern("d MMM yyyy HH:mm[:ss] Z", Locale.ENGLISH),
                ).toInstant().toEpochMilli()
            }
            .getOrNull()
    }
}

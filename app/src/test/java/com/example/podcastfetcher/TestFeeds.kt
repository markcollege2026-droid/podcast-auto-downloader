package com.example.podcastfetcher

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Builders for deterministic RSS fixtures used by the networking and database tests. */
object TestFeeds {

    const val ONE_JAN_2024 = 1704103200000L // Mon, 01 Jan 2024 10:00:00 +0000

    /**
     * RFC-1123 date [offsetMillis] away from the current clock. The default is a minute in the
     * future: an episode only counts as new when its publication date is at or after the moment
     * the podcast was subscribed to, and the suite subscribes and checks within the same second.
     */
    fun recentDate(offsetMillis: Long = 60_000L): String =
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(java.util.Date(System.currentTimeMillis() + offsetMillis))

    /** An item dated just after "now", so a check right after subscribing treats it as new. */
    fun recentItem(guid: String, title: String = "Episode $guid"): Item =
        Item(guid = guid, title = title, pubDate = recentDate())

    /** One <item> of a generated feed. */
    data class Item(
        val guid: String,
        val title: String = "Episode $guid",
        val pubDate: String? = "Mon, 01 Jan 2024 10:00:00 +0000",
        val audioUrl: String? = "https://cdn.example.com/audio/$guid.mp3",
        val mimeType: String? = "audio/mpeg",
        val sizeBytes: Long? = 1024,
        val description: String? = null,
    )

    /** A complete RSS 2.0 document with [items] in the given order. */
    fun rss(
        title: String = "The Example Show",
        author: String = "Jane Doe",
        artwork: String? = "https://example.com/art/show.jpg",
        items: List<Item> = listOf(Item("ep-1")),
    ): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""")
        append("""<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">""")
        append("<channel>")
        append("<title>").append(title).append("</title>")
        append("<link>https://example.com/show</link>")
        append("<itunes:author>").append(author).append("</itunes:author>")
        artwork?.let { append("""<itunes:image href="$it"/>""") }
        items.forEach { item ->
            append("<item>")
            append("<title>").append(item.title).append("</title>")
            append("""<guid isPermaLink="false">""").append(item.guid).append("</guid>")
            item.pubDate?.let { append("<pubDate>").append(it).append("</pubDate>") }
            item.description?.let { append("<description>").append(it).append("</description>") }
            item.audioUrl?.let { url ->
                append("""<enclosure url="$url" length="${item.sizeBytes ?: 1024}" """)
                item.mimeType?.let { append("""type="$it" """) }
                append("/>")
            }
            append("</item>")
        }
        append("</channel></rss>")
    }

    /** An HTML page: something that is served where a feed was expected. */
    fun notAFeed(): String =
        """<!doctype html><html><head><title>Not found</title></head><body>Error</body></html>"""

    /** A feed with a broken closing tag, so the parser has to salvage what it can. */
    fun malformed(): String =
        """<?xml version="1.0"?><rss version="2.0"><channel><title>Broken</title>"""
}

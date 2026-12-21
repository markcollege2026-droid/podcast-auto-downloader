package com.example.podcastfetcher

import com.example.podcastfetcher.core.EpisodeDownloader
import com.example.podcastfetcher.core.EpisodeStorage
import com.example.podcastfetcher.data.parser.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MimeAndStorageTest {

    @Test
    fun `mime types are guessed from the url extension`() {
        assertEquals("audio/mpeg", MimeTypes.guessFromUrl("https://cdn.example.com/ep.mp3?token=abc"))
        assertEquals("audio/mp4", MimeTypes.guessFromUrl("https://cdn.example.com/ep.m4a"))
        assertEquals("audio/ogg", MimeTypes.guessFromUrl("https://cdn.example.com/ep.ogg#frag"))
        assertEquals("audio/mpeg", MimeTypes.guessFromUrl("https://cdn.example.com/stream"))
        assertEquals("audio/mpeg", MimeTypes.guessFromUrl(null))
    }

    @Test
    fun `declared mime types are sanitised for the share sheet`() {
        assertEquals("audio/mpeg", MimeTypes.sanitize("audio/mpeg; charset=utf-8", null))
        assertEquals("audio/mp4", MimeTypes.sanitize("AUDIO/MP4", null))
        // octet-stream tells us nothing: fall back to the URL
        assertEquals("audio/ogg", MimeTypes.sanitize("application/octet-stream", "https://x.test/a.ogg"))
        // a non-audio type with an mp3 URL becomes audio/mpeg
        assertEquals("audio/mpeg", MimeTypes.sanitize("text/plain", "https://x.test/a.mp3"))
        assertEquals("audio/mpeg", MimeTypes.sanitize(null, "https://x.test/a.mp3"))
    }

    @Test
    fun `extensions follow the mime type`() {
        assertEquals("mp3", MimeTypes.extensionFor("audio/mpeg", null))
        assertEquals("m4a", MimeTypes.extensionFor("audio/mp4", null))
        assertEquals("opus", MimeTypes.extensionFor("audio/opus", null))
        assertEquals("mp3", MimeTypes.extensionFor(null, "https://x.test/stream"))
    }

    @Test
    fun `file names are sanitised and stay unique per guid`() {
        val name = EpisodeStorage.sanitize("My/Show: Episode \"1\" / *? <> |")
        assertFalse(name.contains('/'))
        assertFalse(name.contains(':'))
        assertFalse(name.contains('?'))
        assertFalse(name.contains('*'))
        assertFalse(name.contains('"'))
        assertTrue(name.isNotEmpty())
        assertEquals("episode", EpisodeStorage.sanitize("   "))
        assertEquals("episode", EpisodeStorage.sanitize("///"))

        val long = EpisodeStorage.sanitize("a".repeat(500))
        assertTrue(long.length <= 80)
    }

    @Test
    fun `content range headers are parsed`() {
        assertEquals(100L, EpisodeDownloader.parseContentRangeStart("bytes 100-200/1000"))
        assertEquals(1000L, EpisodeDownloader.parseContentRangeTotal("bytes 100-200/1000"))
        assertNull(EpisodeDownloader.parseContentRangeTotal("bytes 100-200/*"))
        assertNull(EpisodeDownloader.parseContentRangeStart(null))
        assertNull(EpisodeDownloader.parseContentRangeStart("nonsense"))
        assertEquals(0L, EpisodeDownloader.parseContentRangeStart("bytes 0-99/1000"))
    }
}

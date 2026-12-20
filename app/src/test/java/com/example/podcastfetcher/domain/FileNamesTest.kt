package com.example.podcastfetcher.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {

    @Test
    fun sanitizeReplacesIllegalCharactersAndCollapsesSpaces() {
        assertEquals("Ep 1_ A_B_ C", FileNames.sanitize("Ep   1: A/B? C"))
    }

    @Test
    fun sanitizeNeverReturnsEmptyOrDotNames() {
        assertEquals("episode", FileNames.sanitize("   "))
        assertEquals("episode", FileNames.sanitize("..."))
        assertEquals("name", FileNames.sanitize("..name.."))
    }

    @Test
    fun sanitizeTruncatesLongTitles() {
        val long = "x".repeat(300)
        assertEquals(120, FileNames.sanitize(long).length)
    }

    @Test
    fun extensionComesFromUrlPathFirst() {
        assertEquals("mp3", FileNames.extensionFor("https://cdn.example.com/a/ep.mp3?x=1", "audio/mp4"))
        assertEquals("m4a", FileNames.extensionFor("https://cdn.example.com/ep.m4a", null))
    }

    @Test
    fun extensionFallsBackToMimeTypeThenMp3() {
        assertEquals("m4a", FileNames.extensionFor("https://cdn.example.com/download.php", "audio/mp4"))
        assertEquals("ogg", FileNames.extensionFor("https://cdn.example.com/stream", "audio/ogg; codecs=vorbis"))
        assertEquals("mp3", FileNames.extensionFor("https://cdn.example.com/stream", null))
    }

    @Test
    fun episodeFileNameCombinesSanitizedTitleAndExtension() {
        assertTrue(FileNames.episodeFileName("Hello: World", "mp3") == "Hello_ World.mp3")
    }
}

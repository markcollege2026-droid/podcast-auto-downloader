package com.example.podcastfetcher.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FeedUrlValidatorTest {

    @Test
    fun httpAndHttpsWithHostAreAccepted() {
        assertNull(FeedUrlValidator.validate("https://example.com/feed.xml"))
        assertNull(FeedUrlValidator.validate("  http://feeds.example.org/show?format=rss  "))
    }

    @Test
    fun otherSchemesAreRejected() {
        assertNotNull(FeedUrlValidator.validate("ftp://example.com/feed.xml"))
        assertNotNull(FeedUrlValidator.validate("example.com/feed.xml"))
    }

    @Test
    fun blankOrHostlessUrlsAreRejected() {
        assertEquals("Enter the feed URL", FeedUrlValidator.validate("   "))
        assertNotNull(FeedUrlValidator.validate("https://"))
        assertNotNull(FeedUrlValidator.validate("https:///path-only"))
    }
}

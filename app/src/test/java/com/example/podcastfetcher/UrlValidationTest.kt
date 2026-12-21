package com.example.podcastfetcher

import com.example.podcastfetcher.ui.search.SearchViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The manual "Enter RSS URL" fallback accepts only http/https and never a local/file scheme. */
class UrlValidationTest {

    @Test
    fun `https and http urls are kept as they are`() {
        assertEquals("https://example.com/feed.xml", SearchViewModel.normalizeUrl("https://example.com/feed.xml"))
        assertEquals("http://example.com/feed.xml", SearchViewModel.normalizeUrl("http://example.com/feed.xml"))
        assertEquals("https://example.com/feed.xml", SearchViewModel.normalizeUrl("  https://example.com/feed.xml  "))
    }

    @Test
    fun `a missing scheme defaults to https`() {
        assertEquals("https://example.com/feed.xml", SearchViewModel.normalizeUrl("example.com/feed.xml"))
        assertEquals("https://feeds.example.com/show", SearchViewModel.normalizeUrl("feeds.example.com/show"))
    }

    @Test
    fun `other schemes are rejected`() {
        assertNull(SearchViewModel.normalizeUrl("ftp://example.com/feed.xml"))
        assertNull(SearchViewModel.normalizeUrl("file:///sdcard/feed.xml"))
        assertNull(SearchViewModel.normalizeUrl("content://media/feed.xml"))
        assertNull(SearchViewModel.normalizeUrl("javascript:alert(1)"))
    }

    @Test
    fun `empty or whitespace input is rejected`() {
        assertNull(SearchViewModel.normalizeUrl(""))
        assertNull(SearchViewModel.normalizeUrl("   "))
    }

    @Test
    fun `a scheme with no host is rejected`() {
        assertNull(SearchViewModel.normalizeUrl("https://"))
        assertNull(SearchViewModel.normalizeUrl("http://"))
    }

    @Test
    fun `urls containing spaces are rejected`() {
        assertNull(SearchViewModel.normalizeUrl("https://example.com/my feed.xml"))
    }
}

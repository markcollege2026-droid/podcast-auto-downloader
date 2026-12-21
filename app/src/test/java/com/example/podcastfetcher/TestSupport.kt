package com.example.podcastfetcher

import org.kxml2.io.KXmlParser

/** Shared helpers for JVM unit tests. */
object TestSupport {

    /**
     * Reads a fixture from src/test/resources/fixtures.
     * @throws IllegalArgumentException when the fixture is missing (a test should fail loudly)
     */
    fun fixture(name: String): String =
        TestSupport::class.java.classLoader
            ?.getResourceAsStream("fixtures/$name")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: error("Missing test fixture: $name")

    /**
     * A real org.xmlpull.v1 parser for JVM tests. android.util.Xml is only a stub on the JVM,
     * so tests inject kxml2 through RssParser's parserFactory parameter.
     */
    fun kxmlParser(): KXmlParser = KXmlParser()
}

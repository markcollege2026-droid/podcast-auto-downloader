package com.example.podcastfetcher

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the Android 14 foreground-service configuration that a download depends on.
 *
 * DownloadEpisodeWorker promotes itself to the foreground (via WorkManager) to show a progress
 * notification. On API 34 a foreground service MUST declare `android:foregroundServiceType`
 * in the manifest or `startForeground()` throws `MissingForegroundServiceTypeException`.
 * WorkManager 2.9.1 ships `SystemForegroundService` without a type and does not catch that
 * exception, so without our manifest override the process crashes the moment a download
 * starts. This test locks the override (and the matching permission) in place.
 */
class ForegroundServiceManifestTest {

    private fun manifestFile(): File {
        // Gradle runs unit tests with the module directory (app/) as the working directory,
        // but resolve both layouts so the test also passes when run from the repo root.
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("AndroidManifest.xml not found; working dir is ${File(".").absolutePath}")
    }

    private fun manifestText(): String = manifestFile().readText()

    @Test
    fun `workmanager foreground service declares the dataSync type`() {
        val xml = manifestText()
        val service = Regex(
            "<service\\s[^>]*SystemForegroundService[^>]*/?>",
            RegexOption.DOT_MATCHES_ALL,
        ).find(xml)?.value
        assertTrue(
            "SystemForegroundService <service> override is missing from AndroidManifest.xml",
            service != null,
        )
        assertTrue(
            "SystemForegroundService must declare android:foregroundServiceType=\"dataSync\"",
            service!!.contains("android:foregroundServiceType=\"dataSync\""),
        )
    }

    @Test
    fun `foreground service type permission is declared`() {
        val xml = manifestText()
        assertTrue(
            "android.permission.FOREGROUND_SERVICE is required on API 28+",
            xml.contains("android.permission.FOREGROUND_SERVICE\""),
        )
        assertTrue(
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC is required for the dataSync type",
            xml.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"),
        )
    }

    @Test
    fun `download worker passes the matching type to ForegroundInfo`() {
        // The manifest type and the value passed to ForegroundInfo must agree; passing 0 makes
        // Android fall back to the manifest value, but being explicit keeps the two in sync.
        val source = listOf(
            File("src/main/java/com/example/podcastfetcher/work/DownloadEpisodeWorker.kt"),
            File("app/src/main/java/com/example/podcastfetcher/work/DownloadEpisodeWorker.kt"),
        ).firstOrNull { it.isFile } ?: error("DownloadEpisodeWorker.kt not found")
        val text = source.readText()
        assertTrue(
            "DownloadEpisodeWorker should pass FOREGROUND_SERVICE_TYPE_DATA_SYNC",
            text.contains("FOREGROUND_SERVICE_TYPE_DATA_SYNC"),
        )
        assertTrue(
            "DownloadEpisodeWorker should override getForegroundInfo() for expedited work",
            text.contains("override suspend fun getForegroundInfo()"),
        )
    }
}

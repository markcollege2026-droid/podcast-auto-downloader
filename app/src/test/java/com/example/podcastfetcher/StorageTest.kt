package com.example.podcastfetcher

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.podcastfetcher.core.EpisodeStorage
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.model.EpisodeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Area G — storage: file naming, deletion, accounting and orphan recovery.
 *
 * MimeAndStorageTest already covers mime guessing and the basic sanitiser rules; this class
 * focuses on the file-system behaviour the download flow depends on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageTest {

    private lateinit var storage: EpisodeStorage

    @Before
    fun setUp() {
        storage = EpisodeStorage(ApplicationProvider.getApplicationContext<Context>())
        storage.rootDir().listFiles()?.forEach { it.delete() }
    }

    private fun episode(
        id: Long = 1,
        guid: String = "guid-1",
        title: String = "Episode 1",
        mimeType: String? = "audio/mpeg",
        audioUrl: String? = "https://cdn.example.com/1.mp3",
    ) = EpisodeEntity(
        id = id,
        podcastId = 1,
        guid = guid,
        title = title,
        description = null,
        pubDate = null,
        audioUrl = audioUrl,
        mimeType = mimeType,
        sizeBytes = null,
        durationSec = null,
        status = EpisodeStatus.DOWNLOADED,
        discoveredAt = 0L,
    )

    // ------------------------------------------------------------------
    // Naming
    // ------------------------------------------------------------------

    @Test
    fun `illegal file name characters are replaced`() {
        assertEquals("my-show-episode-1", EpisodeStorage.sanitize("My/Show: Episode*1?"))
    }

    @Test
    fun `control characters and line breaks collapse into single separators`() {
        assertEquals("a-b-c", EpisodeStorage.sanitize("a\tb\u0000c"))
    }

    @Test
    fun `non ascii characters cannot produce an unusable name`() {
        assertEquals("caf", EpisodeStorage.sanitize("Caf\u00e9"))
    }

    @Test
    fun `empty or symbol only names fall back to a usable default`() {
        assertEquals("episode", EpisodeStorage.sanitize("///"))
        assertEquals("episode", EpisodeStorage.sanitize("   "))
        assertEquals("episode", EpisodeStorage.sanitize("..."))
    }

    @Test
    fun `names are capped at eighty characters`() {
        assertEquals(80, EpisodeStorage.sanitize("A".repeat(200)).length)
    }

    @Test
    fun `the same title with different guids lands in different files`() {
        val first = storage.targetFile(episode(guid = "guid-a"), "My Show")
        val second = storage.targetFile(episode(guid = "guid-b"), "My Show")

        assertNotEquals(first, second)
        assertEquals(first.parentFile, second.parentFile)
    }

    @Test
    fun `the target file keeps the extension matching the audio type`() {
        val file = storage.targetFile(episode(mimeType = "audio/mp4"), "My Show")
        assertTrue("expected an .m4a file, got ${file.name}", file.name.endsWith(".m4a"))
        assertTrue(file.absolutePath.startsWith(storage.rootDir().absolutePath))
    }

    @Test
    fun `a missing podcast title still produces a file name`() {
        val file = storage.targetFile(episode(), null)
        assertTrue(file.name.endsWith(".mp3"))
        assertTrue(file.name.startsWith("episode-1"))
    }

    @Test
    fun `the temp file sits next to the final file with a part suffix`() {
        val final = storage.targetFile(episode(), "My Show")
        val temp = storage.tempFileFor(final)

        assertEquals(final.parentFile, temp.parentFile)
        assertTrue(temp.name.endsWith(".part"))
        assertEquals("${final.name}.part", temp.name)
    }

    // ------------------------------------------------------------------
    // Deletion and accounting
    // ------------------------------------------------------------------

    @Test
    fun `delete removes both the file and its partial download`() {
        val final = storage.targetFile(episode(), "My Show")
        final.writeBytes(byteArrayOf(1, 2, 3))
        val temp = storage.tempFileFor(final)
        temp.writeBytes(byteArrayOf(9))

        assertTrue(storage.delete(final.absolutePath))

        assertFalse(final.exists())
        assertFalse(temp.exists())
    }

    @Test
    fun `delete reports false for a file that is already gone`() {
        val missing = File(storage.rootDir(), "does-not-exist.mp3")
        assertFalse(storage.delete(missing.absolutePath))
        assertFalse(storage.delete(null))
        assertFalse(storage.delete("   "))
    }

    @Test
    fun `exists requires a non empty file`() {
        val file = File(storage.rootDir(), "check.mp3")
        file.writeBytes(ByteArray(0))
        assertFalse("an empty file is not a finished download", storage.exists(file.absolutePath))

        file.writeBytes(byteArrayOf(1))
        assertTrue(storage.exists(file.absolutePath))

        assertFalse(storage.exists(null))
        assertFalse(storage.exists(""))
    }

    @Test
    fun `sizeOf reports zero for missing files and real bytes otherwise`() {
        val file = File(storage.rootDir(), "size.mp3")
        assertEquals(0L, storage.sizeOf(file.absolutePath))
        file.writeBytes(ByteArray(17))
        assertEquals(17L, storage.sizeOf(file.absolutePath))
    }

    @Test
    fun `totalBytes sums every file in the episode directory`() {
        File(storage.rootDir(), "a.mp3").writeBytes(ByteArray(10))
        File(storage.rootDir(), "b.mp3").writeBytes(ByteArray(7))

        assertEquals(17L, storage.totalBytes())
    }

    // ------------------------------------------------------------------
    // Orphan recovery
    // ------------------------------------------------------------------

    @Test
    fun `orphan cleanup keeps referenced audio and removes everything else`() {
        val kept = File(storage.rootDir(), "kept.mp3").apply { writeBytes(byteArrayOf(1)) }
        val orphan = File(storage.rootDir(), "orphan.mp3").apply { writeBytes(byteArrayOf(2)) }
        val partial = File(storage.rootDir(), "crashed.mp3.part").apply { writeBytes(byteArrayOf(3)) }
        val notes = File(storage.rootDir(), "notes.txt").apply { writeBytes(byteArrayOf(4)) }

        assertTrue("fixture kept", kept.exists())
        assertTrue("fixture orphan", orphan.exists())
        assertTrue("fixture partial", partial.exists())
        assertTrue("fixture notes", notes.exists())

        val removed = storage.deleteOrphans(setOf(kept.absolutePath))

        assertEquals("exactly the orphan and the partial go", 2, removed)
        assertTrue("referenced file must survive", kept.exists())
        assertFalse("unreferenced audio must be removed", orphan.exists())
        assertFalse("leftover .part files are the recovery case", partial.exists())
        assertTrue("non audio files are not touched", notes.exists())
    }

    @Test
    fun `orphan cleanup is a no-op when every file is referenced`() {
        val kept = File(storage.rootDir(), "kept.mp3").apply { writeBytes(byteArrayOf(1)) }

        assertEquals(0, storage.deleteOrphans(setOf(kept.absolutePath)))
        assertTrue(kept.exists())
    }
}

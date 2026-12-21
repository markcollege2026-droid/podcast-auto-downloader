package com.example.podcastfetcher.core

import android.content.Context
import com.example.podcastfetcher.data.db.EpisodeEntity
import com.example.podcastfetcher.data.parser.MimeTypes
import java.io.File
import java.util.Locale

/**
 * Owns the on-disk layout of downloaded episodes.
 *
 * Files live in app-specific external storage (getExternalFilesDir) so no storage permission is
 * needed on any supported API level, and are exposed to other apps only through the FileProvider.
 */
class EpisodeStorage(private val context: Context) {

    /** Root directory for episode files; falls back to internal storage if external is missing. */
    fun rootDir(): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, SUBDIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Builds a safe, unique file for an episode, e.g. "My-Show_episode-1_a1b2c3.mp3". */
    fun targetFile(episode: EpisodeEntity, podcastTitle: String?): File {
        val ext = MimeTypes.extensionFor(episode.mimeType, episode.audioUrl)
        val base = sanitize("${podcastTitle.orEmpty()} ${episode.title}".trim().ifEmpty { "episode-${episode.id}" })
        val hash = Integer.toHexString(episode.guid.hashCode())
        val name = "${base.take(80)}_$hash.$ext"
        return File(rootDir(), name)
    }

    /** Temporary file used while downloading; the final file is renamed into place on success. */
    fun tempFileFor(finalFile: File): File = File(finalFile.parentFile, "${finalFile.name}.part")

    fun fileForPath(path: String?): File? = path?.takeIf { it.isNotBlank() }?.let { File(it) }

    fun exists(path: String?): Boolean = fileForPath(path)?.let { it.exists() && it.length() > 0 } ?: false

    fun delete(path: String?): Boolean {
        val file = fileForPath(path) ?: return false
        val temp = tempFileFor(file)
        if (temp.exists()) temp.delete()
        return if (file.exists()) file.delete() else false
    }

    fun sizeOf(path: String?): Long = fileForPath(path)?.takeIf { it.exists() }?.length() ?: 0L

    /** Total bytes of all files in the episode directory. */
    fun totalBytes(): Long =
        rootDir().listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    /** Removes any file in the directory that no database row references. */
    fun deleteOrphans(referencedPaths: Set<String>): Int {
        var removed = 0
        rootDir().listFiles()?.forEach { file ->
            if (file.isFile && file.absolutePath !in referencedPaths &&
                (file.name.endsWith(".part") || file.name.substringAfterLast('.', "") in AUDIO_EXTS)
            ) {
                if (file.delete()) removed++
            }
        }
        return removed
    }

    companion object {
        const val SUBDIR = "podcasts"
        private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "3gp")

        /** Makes a string safe to use as a file name on FAT32/exFAT/sdcardfs. */
        fun sanitize(raw: String): String {
            val cleaned = raw
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .trimEnd('.')
            val ascii = cleaned.map { ch ->
                if (ch.code in 32..126) ch else '_'
            }.joinToString("")
            return ascii
                .replace(Regex("_+"), "_")
                .replace(Regex("^[_.\\s]+|[_.\\s]+$"), "")
                .ifEmpty { "episode" }
                .take(80)
                .lowercase(Locale.US)
                .replace(' ', '-')
        }
    }
}

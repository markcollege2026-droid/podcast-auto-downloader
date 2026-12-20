package com.example.podcastfetcher.data.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.podcastfetcher.domain.EpisodeFileStore
import java.io.File
import java.io.IOException

data class StoredFile(val uri: String, val displayName: String)

/**
 * Publishes a finished download.
 * - API 29+: inserts into MediaStore Downloads/<podcast>/ (no storage permission needed).
 * - API 26-28: app-specific external storage, Downloads/<podcast>/.
 */
class EpisodeStorage(private val context: Context) : EpisodeFileStore {

    fun publish(source: File, podcastFolder: String, fileName: String, mimeType: String): StoredFile =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishToMediaStore(source, podcastFolder, fileName, mimeType)
        } else {
            publishToAppStorage(source, podcastFolder, fileName)
        }

    private fun publishToMediaStore(
        source: File,
        folder: String,
        fileName: String,
        mimeType: String,
    ): StoredFile {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$folder/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore refused to create $fileName")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Cannot open MediaStore entry")
            out.use { stream -> source.inputStream().use { it.copyTo(stream) } }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            val finalName = queryDisplayName(uri) ?: fileName
            return StoredFile(uri = uri.toString(), displayName = finalName)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun publishToAppStorage(source: File, folder: String, fileName: String): StoredFile {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val dir = File(base, folder).apply { mkdirs() }
        val target = uniqueFile(dir, fileName)
        source.copyTo(target, overwrite = false)
        return StoredFile(uri = Uri.fromFile(target).toString(), displayName = target.name)
    }

    override fun delete(uri: String): Boolean = runCatching {
        val parsed = Uri.parse(uri)
        if (parsed.scheme == "content") {
            context.contentResolver.delete(parsed, null, null) > 0
        } else {
            File(parsed.path ?: return@runCatching false).delete()
        }
    }.getOrDefault(false)

    private fun queryDisplayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($n)$ext")
            n++
        }
        return candidate
    }
}

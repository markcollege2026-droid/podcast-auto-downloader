package com.example.podcastfetcher.core

import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.podcastfetcher.data.parser.MimeTypes
import com.example.podcastfetcher.work.ShareResultReceiver
import java.io.File

/**
 * Builds the system share sheet intent for a downloaded episode.
 *
 * The audio file is exposed through the app's FileProvider (authority
 * `${applicationId}.fileprovider`) so other apps can read it without any storage permission.
 * The chooser lists Quick Share (Nearby Share), Bluetooth and every other audio-capable target
 * installed on the device; we never implement a transfer stack ourselves.
 */
object ShareHelper {

    const val AUTHORITY_SUFFIX = ".fileprovider"

    fun authority(context: Context): String = context.packageName + AUTHORITY_SUFFIX

    fun contentUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, authority(context), file)

    /**
     * The ACTION_SEND intent for one audio file. Exported so it can be asserted in tests
     * (type, EXTRA_STREAM, read permission flags).
     */
    fun buildSendIntent(context: Context, file: File, mimeType: String?, title: String): Intent {
        val uri = contentUri(context, file)
        val type = MimeTypes.sanitize(mimeType, file.name)
        return Intent(Intent.ACTION_SEND).apply {
            this.type = type
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, title)
            clipData = ClipData.newUri(context.contentResolver, title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** IntentSender that reports the chosen target back to [ShareResultReceiver]. */
    fun chooserCallback(context: Context, episodeId: Long): PendingIntent {
        // Mutable is required on API 31+ because the system fills in EXTRA_CHOSEN_COMPONENT.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_BASE + (episodeId % 100_000).toInt(),
            ShareResultReceiver.intent(context, episodeId),
            flags,
        )
    }

    /**
     * The chooser the UI launches. Returns null when the file has disappeared, so the caller
     * can show an error instead of crashing.
     */
    fun buildChooser(
        context: Context,
        episodeId: Long,
        file: File,
        mimeType: String?,
        title: String,
    ): Intent? {
        if (!file.exists() || file.length() == 0L) return null
        val send = buildSendIntent(context, file, mimeType, title)
        val chooser = Intent.createChooser(send, "Share episode").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP_MR1) {
                putExtra(Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER, chooserCallback(context, episodeId))
            }
        }
        return chooser
    }

    /**
     * ACTION_VIEW intent to play a downloaded episode in an external player.
     */
    fun buildPlayIntent(context: Context, file: File, mimeType: String?): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            val uri = contentUri(context, file)
            setDataAndType(uri, MimeTypes.sanitize(mimeType, file.name))
            clipData = ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private const val REQUEST_CODE_BASE = 400_000
}

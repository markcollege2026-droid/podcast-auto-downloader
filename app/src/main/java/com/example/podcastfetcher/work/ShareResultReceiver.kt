package com.example.podcastfetcher.work

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.example.podcastfetcher.PodcastFetcherApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Receives the result of the system share chooser.
 *
 * The chooser is started with an IntentSender pointing at this receiver
 * (Intent.EXTRA_CHOSEN_COMPONENT). Android reports WHICH app the user picked; it never reports
 * whether a Quick Share / Bluetooth transfer succeeded. So this receiver only records the target
 * and moves the episode to SHARE_PENDING, keeping the file on disk.
 */
class ShareResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val episodeId = intent.getLongExtra(EXTRA_EPISODE_ID, -1L)
        if (episodeId <= 0) return
        val container = (context.applicationContext as? PodcastFetcherApp)?.container ?: return

        val component: ComponentName? = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT, ComponentName::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT)
        }
        val target = component?.flattenToShortString()
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                container.episodeRepository.onShareTargetSelected(episodeId, target)
                container.onShareTargetSelected(episodeId)
            } catch (e: Exception) {
                // Never crash a receiver.
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_SHARE_RESULT = "com.example.podcastfetcher.action.SHARE_RESULT"
        const val EXTRA_EPISODE_ID = "episode_id"

        fun intent(context: Context, episodeId: Long): Intent =
            Intent(context, ShareResultReceiver::class.java).apply {
                action = ACTION_SHARE_RESULT
                putExtra(EXTRA_EPISODE_ID, episodeId)
            }
    }
}

package com.example.podcastfetcher

import android.app.Application
import android.util.Log
import com.example.podcastfetcher.work.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PodcastApp : Application() {

    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        ensurePeriodicCheckScheduled()
    }

    /**
     * WorkManager persists its schedules across reboots, but the check is re-enqueued on every
     * app start as well. KEEP means an existing schedule is left untouched; a missing one is recreated.
     */
    private fun ensurePeriodicCheckScheduled() {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            val settings = container.settingsStore.current()
            if (settings.feedUrl.isBlank()) return@launch
            container.workScheduler.ensurePeriodicCheck(settings)
            Log.i(TAG, "Periodic feed check ensured every ${settings.intervalMinutes} minutes")
        }
    }

    private companion object {
        const val TAG = "PodcastApp"
    }
}

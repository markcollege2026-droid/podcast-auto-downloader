package com.example.podcastfetcher.ui.common

import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Human-readable formatting helpers used across the UI. */
object Formatters {

    fun date(epochMillis: Long?): String {
        if (epochMillis == null) return "Unknown date"
        return DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(epochMillis))
    }

    fun dateTime(epochMillis: Long?): String {
        if (epochMillis == null) return "Never"
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis))
    }

    /** 3725 -> "1h 2m", 125 -> "2m", 42 -> "42s" */
    fun duration(seconds: Long?): String {
        if (seconds == null || seconds <= 0) return ""
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m"
            else -> "${s}s"
        }
    }

    /** 1536 -> "1.5 KB", 5_242_880 -> "5.0 MB" */
    fun bytes(count: Long): String {
        if (count < 0) return "0 B"
        if (count < 1024) return "$count B"
        val kb = count / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun intervalLabel(minutes: Int): String = when (minutes) {
        15 -> "15 minutes"
        30 -> "30 minutes"
        60 -> "1 hour"
        180 -> "3 hours"
        360 -> "6 hours"
        720 -> "12 hours"
        1440 -> "24 hours"
        else -> "$minutes minutes"
    }
}

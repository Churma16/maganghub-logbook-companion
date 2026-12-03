package id.churma.maganghubcompanion.util

import id.churma.maganghubcompanion.MagangHubApp
import id.churma.maganghubcompanion.data.model.ActivityLogCategory
import id.churma.maganghubcompanion.data.model.ActivityLogEntry
import id.churma.maganghubcompanion.data.model.ActivityLogLevel
import id.churma.maganghubcompanion.data.storage.EncryptedPreferences

/**
 * Safe, non-throwing recorder for local 7-day activity audit logs.
 */
object ActivityLogRecorder {

    fun record(
        storage: EncryptedPreferences? = defaultStorage(),
        category: ActivityLogCategory,
        level: ActivityLogLevel = ActivityLogLevel.INFO,
        title: String,
        subtitle: String,
        eventCode: String,
        rawDetails: String = "",
        timestampMillis: Long = System.currentTimeMillis()
    ) {
        if (storage == null) return
        try {
            storage.appendActivityLog(
                ActivityLogEntry(
                    timestampMillis = timestampMillis,
                    category = category,
                    level = level,
                    title = title,
                    subtitle = subtitle,
                    eventCode = eventCode,
                    rawDetails = rawDetails
                ),
                nowMillis = timestampMillis
            )
        } catch (_: Throwable) {
            // Never let audit logging break attendance checks or reminders
        }
    }

    private fun defaultStorage(): EncryptedPreferences? {
        return try {
            MagangHubApp.instance.encryptedPreferences
        } catch (_: Throwable) {
            null
        }
    }
}

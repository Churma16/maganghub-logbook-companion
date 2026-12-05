package id.churma.maganghubcompanion.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import id.churma.maganghubcompanion.MagangHubApp
import id.churma.maganghubcompanion.data.model.ActivityLogCategory
import id.churma.maganghubcompanion.data.model.ActivityLogLevel
import id.churma.maganghubcompanion.util.ActivityLogRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles exact alarms dispatched by AlarmManager and quick action clicks from notifications.
 */
class AttendanceAlarmReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "AttendanceAlarmReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(TAG, "Received broadcast action: $action")

        when (action) {
            AttendanceAlarmScheduler.ACTION_ALARM_TRIGGER -> {
                Log.i(TAG, "Alarm triggered: enqueuing immediate attendance verification...")
                AttendanceCheckWorker.enqueueImmediateCheck(context, AttendanceCheckWorker.TRIGGER_ALARM)
            }
            NotificationHelper.ACTION_CHECK_NOW -> {
                Log.i(TAG, "User triggered 'Sudah isi' / 'Cek Ulang' from notification action")
                try {
                    android.widget.Toast.makeText(context, "Memeriksa status logbook...", android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Log.w(TAG, "Could not show check toast", e)
                }
                AttendanceCheckWorker.enqueueImmediateCheck(context, AttendanceCheckWorker.TRIGGER_NOTIFICATION)
            }
            NotificationHelper.ACTION_SNOOZE_30 -> {
                val interval = try {
                    MagangHubApp.instance.encryptedPreferences.getReminderSettings().intervalMinutes
                } catch (e: Exception) { 30 }
                val effectiveInterval = if (interval > 0) interval else 30
                Log.i(TAG, "User triggered 'Tunda' from notification action ($effectiveInterval minutes)")
                try {
                    android.widget.Toast.makeText(context, "Pengingat ditunda $effectiveInterval menit", android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Log.w(TAG, "Could not show snooze toast", e)
                }
                AttendanceAlarmScheduler.snooze(context, effectiveInterval)
                ActivityLogRecorder.record(
                    category = ActivityLogCategory.REMINDER,
                    level = ActivityLogLevel.INFO,
                    title = "Pengingat ditunda",
                    subtitle = "Ditunda $effectiveInterval menit dari notifikasi",
                    eventCode = "reminder.snooze",
                    rawDetails = "interval=${effectiveInterval}m"
                )
            }
            NotificationHelper.ACTION_SNOOZE_MENTOR_ONE_DAY -> {
                Log.i(TAG, "User triggered 'Tunda 1 Hari' mentor reminder snooze")
                NotificationHelper.cancelMentorReminder(context)
                try {
                    android.widget.Toast.makeText(context, "Pengingat mentor ditunda 1 hari", android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Log.w(TAG, "Could not show snooze toast", e)
                }
                val snoozedUntil = System.currentTimeMillis() + (24 * 60 * 60 * 1000L)
                try {
                    MagangHubApp.instance.encryptedPreferences.saveMentorSnoozedUntil(snoozedUntil)
                } catch (e: NoSuchMethodError) {
                    val prefs = MagangHubApp.instance.encryptedPreferences
                    val settings = prefs.getReminderSettings()
                    prefs.saveReminderSettings(settings.copy(mentorSnoozedUntil = snoozedUntil))
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to persist mentor snooze timestamp", e)
                }

                try {
                    val repo = MagangHubApp.instance.attendanceRepository
                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            repo.snoozeMentorReminderOneDay()
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to execute repo.snoozeMentorReminderOneDay()", e)
                        } finally {
                            pendingResult.finish()
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Could not launch repo snooze coroutine", e)
                }
            }
            else -> {
                Log.w(TAG, "Unhandled broadcast action: $action")
            }
        }
    }
}

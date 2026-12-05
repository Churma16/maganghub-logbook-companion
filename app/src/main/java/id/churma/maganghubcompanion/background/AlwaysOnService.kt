package id.churma.maganghubcompanion.background

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import id.churma.maganghubcompanion.MagangHubApp
import id.churma.maganghubcompanion.data.repository.AttendanceRepositoryImpl
import id.churma.maganghubcompanion.widget.AttendanceWidgetHelper
import id.churma.maganghubcompanion.widget.WidgetDataSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.ZonedDateTime

/**
 * Optional persistent Foreground Service keeping background attendance sync
 * and the home screen widget alive on aggressive OEM task killers.
 */
class AlwaysOnService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy startForegroundService() contract before any early stopSelf()
        val notification = NotificationHelper.buildAlwaysOnNotification(
            applicationContext,
            WidgetDataSnapshot.fromPreferences(applicationContext)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NotificationHelper.NOTIFICATION_ID_ALWAYS_ON,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NotificationHelper.NOTIFICATION_ID_ALWAYS_ON, notification)
        }

        val prefs = (applicationContext as? MagangHubApp)?.encryptedPreferences
        val shouldRun = if (prefs != null) {
            shouldStartService(
                alwaysOnEnabled = prefs.getReminderSettings().alwaysOnServiceEnabled,
                hasCredentials = prefs.hasCredentials()
            )
        } else {
            false
        }

        if (!shouldRun) {
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        startPeriodicLoop()
        return START_STICKY
    }

    private fun startPeriodicLoop() {
        if (loopJob?.isActive == true) return
        loopJob = serviceScope.launch {
            while (isActive) {
                delay(TICK_INTERVAL_MS)
                try {
                    runTick()
                } catch (e: Exception) {
                    Log.e(TAG, "Error during Always-On periodic tick", e)
                }
            }
        }
    }

    private suspend fun runTick() {
        val prefs = (applicationContext as? MagangHubApp)?.encryptedPreferences ?: return
        val settings = prefs.getReminderSettings()
        if (!shouldStartService(settings.alwaysOnServiceEnabled, prefs.hasCredentials())) {
            stopSelf()
            return
        }

        AttendanceWidgetHelper.updateWidget(applicationContext)

        val todayDate = ZonedDateTime.now(AttendanceAlarmScheduler.ZONE_WIB).toLocalDate().toString()
        val cachedHomeData = prefs.getLastHomeData()
        val isConfirmed = AttendanceCheckWorker.shouldSkipAttendanceCheck(
            todayDateString = todayDate,
            cachedDate = cachedHomeData?.date,
            cachedHasAttendance = cachedHomeData?.hasAttendance == true,
            cachedIsHolidayOrOff = cachedHomeData?.let { it.isHoliday || it.isScheduledOffDay } == true,
            cachedActiveInternship = cachedHomeData?.activeInternship ?: true
        )
        val isMentorDue = AttendanceRepositoryImpl.isMentorCheckDue(
            currentTimeMillis = System.currentTimeMillis(),
            lastCheckMillis = prefs.getLastMentorCheckTimestamp(),
            ttlMillis = AttendanceRepositoryImpl.mentorTtlMillis(settings)
        )
        val skipNetwork = AttendanceCheckWorker.shouldSkipNetworkCheck(
            isAttendanceAlreadyConfirmed = isConfirmed,
            isMentorReminderEnabled = settings.mentorReminderEnabled,
            isMentorCheckDue = isMentorDue
        )

        if (!skipNetwork) {
            AttendanceCheckWorker.enqueueImmediateCheck(applicationContext, AttendanceCheckWorker.TRIGGER_ALWAYS_ON)
        }
    }

    override fun onDestroy() {
        isRunning = false
        loopJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AlwaysOnService"
        private const val TICK_INTERVAL_MS = 15 * 60 * 1000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun shouldStartService(alwaysOnEnabled: Boolean, hasCredentials: Boolean): Boolean {
            return alwaysOnEnabled && hasCredentials
        }

        fun syncState(context: Context) {
            val appContext = context.applicationContext ?: context
            val prefs = (appContext as? MagangHubApp)?.encryptedPreferences ?: return
            val shouldRun = shouldStartService(
                alwaysOnEnabled = prefs.getReminderSettings().alwaysOnServiceEnabled,
                hasCredentials = prefs.hasCredentials()
            )
            val intent = Intent(appContext, AlwaysOnService::class.java)
            try {
                if (shouldRun) {
                    ContextCompat.startForegroundService(appContext, intent)
                } else {
                    appContext.stopService(intent)
                }
            } catch (e: Exception) {
                // On Android 12+, background start without battery exemption throws ForegroundServiceStartNotAllowedException
                Log.w(TAG, "Unable to sync AlwaysOnService state (shouldRun=$shouldRun)", e)
            }
        }
    }
}

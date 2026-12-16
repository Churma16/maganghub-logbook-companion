package id.churma.maganghubcompanion.background

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import id.churma.maganghubcompanion.MagangHubApp
import id.churma.maganghubcompanion.data.api.ForbiddenException
import id.churma.maganghubcompanion.data.api.RateLimitedException
import id.churma.maganghubcompanion.data.api.UnauthorizedSessionException
import id.churma.maganghubcompanion.data.model.AttendanceCheckResult
import id.churma.maganghubcompanion.data.model.AttendanceHomeData
import id.churma.maganghubcompanion.data.model.AttendanceStatus
import id.churma.maganghubcompanion.data.model.ReminderSettings
import id.churma.maganghubcompanion.data.model.SchedulerConcern
import id.churma.maganghubcompanion.data.model.SchedulerRunOutcome
import id.churma.maganghubcompanion.data.model.SchedulerRunTimeline
import id.churma.maganghubcompanion.data.repository.AttendanceRepositoryImpl
import id.churma.maganghubcompanion.util.SchedulerRunRecorder
import id.churma.maganghubcompanion.widget.AttendanceWidgetHelper
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Background CoroutineWorker executing attendance checks against MagangHub Monev API.
 * Integrates directly with AttendanceRepository, NotificationHelper, and AttendanceAlarmScheduler.
 */
class AttendanceCheckWorker(
    private val appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "AttendanceCheckWorker"
        const val PERIODIC_WORK_NAME = "maganghub_periodic_attendance_check"
        const val IMMEDIATE_WORK_NAME = "maganghub_immediate_attendance_check"

        const val KEY_TRIGGER_SOURCE = "trigger_source"
        const val TRIGGER_PERIODIC = "periodic"
        const val TRIGGER_MENTOR_PERIODIC = "mentor_periodic"
        const val TRIGGER_ALARM = "alarm"
        const val TRIGGER_ALWAYS_ON = "always_on"
        const val TRIGGER_NOTIFICATION = "notification"
        const val TRIGGER_MANUAL = "manual"
        const val AUTO_CHECK_DEDUP_WINDOW_MS = 2 * 60 * 1000L

        private val workerMutex = Mutex()

        fun isAutomaticTrigger(triggerSource: String): Boolean = when (triggerSource) {
            TRIGGER_PERIODIC,
            TRIGGER_MENTOR_PERIODIC,
            TRIGGER_ALARM,
            TRIGGER_ALWAYS_ON -> true
            else -> false
        }

        fun shouldSkipDuplicateAutoCheck(
            triggerSource: String,
            currentTimeMillis: Long,
            lastCheckMillis: Long,
            dedupWindowMillis: Long = AUTO_CHECK_DEDUP_WINDOW_MS
        ): Boolean {
            if (!isAutomaticTrigger(triggerSource)) return false
            if (lastCheckMillis <= 0L) return false
            val elapsed = currentTimeMillis - lastCheckMillis
            return elapsed in 0L until dedupWindowMillis
        }

        /**
         * Enqueues a periodic background check (every 15-30 minutes) as a durable safety net.
         */
        fun enqueuePeriodicCheck(context: Context, intervalMinutes: Long = 30) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = PeriodicWorkRequestBuilder<AttendanceCheckWorker>(
                intervalMinutes.coerceAtLeast(15), TimeUnit.MINUTES,
                5, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_TRIGGER_SOURCE to TRIGGER_PERIODIC))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest
            )
            Log.i(TAG, "Enqueued periodic WorkManager check every $intervalMinutes minutes.")
        }

        /**
         * Enqueues an immediate one-time check.
         */
        fun enqueueImmediateCheck(context: Context, triggerSource: String = TRIGGER_MANUAL) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<AttendanceCheckWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_TRIGGER_SOURCE to triggerSource))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                workRequest
            )
            Log.i(TAG, "Enqueued immediate OneTimeWorkRequest for attendance check (source=$triggerSource).")
        }

        /**
         * Pure function to determine whether network attendance check should be skipped.
         * Skips network call when today's status is already settled (attended, holiday/off-day, or inactive internship).
         * Does NOT skip outside reminder window if not attended yet, allowing daytime attendance sync.
         */
        fun shouldSkipAttendanceCheck(
            todayDateString: String,
            cachedDate: String?,
            cachedHasAttendance: Boolean,
            cachedIsHolidayOrOff: Boolean = false,
            cachedActiveInternship: Boolean = true
        ): Boolean {
            if (cachedDate != todayDateString) return false
            return cachedHasAttendance || cachedIsHolidayOrOff || !cachedActiveInternship
        }

        fun shouldSkipAttendanceCheck(
            todayDateString: String,
            cachedHomeData: AttendanceHomeData?
        ): Boolean = shouldSkipAttendanceCheck(
            todayDateString = todayDateString,
            cachedDate = cachedHomeData?.date,
            cachedHasAttendance = cachedHomeData?.hasAttendance == true,
            cachedIsHolidayOrOff = cachedHomeData?.let { it.isHoliday || it.isScheduledOffDay } == true,
            cachedActiveInternship = cachedHomeData?.activeInternship ?: true
        )

        /**
         * Pure function to determine whether network check should be skipped.
         * Returns true only when today's attendance has been confirmed AND mentor check is not due.
         */
        fun shouldSkipNetworkCheck(
            isAttendanceAlreadyConfirmed: Boolean,
            isMentorReminderEnabled: Boolean,
            isMentorCheckDue: Boolean
        ): Boolean {
            return isAttendanceAlreadyConfirmed && !(isMentorReminderEnabled && isMentorCheckDue)
        }
    }

    override suspend fun doWork(): Result = workerMutex.withLock {
        Log.i(TAG, "Starting background attendance verification cycle...")

        val nowWib = ZonedDateTime.now(AttendanceAlarmScheduler.ZONE_WIB)
        val todayDateString = nowWib.toLocalDate().toString()
        val currentTimeString = nowWib.format(DateTimeFormatter.ofPattern("HH:mm"))

        AttendanceAlarmScheduler.checkAndResetDailyRollover(appContext, todayDateString)

        val prefs = try {
            MagangHubApp.instance.encryptedPreferences
        } catch (_: Exception) {
            null
        }
        val settings = prefs?.getReminderSettings() ?: ReminderSettings()
        val cachedHomeData = prefs?.getLastHomeData()
        val lastCheckMillis = prefs?.getLastCheckTimestamp() ?: 0L
        val rawTrigger = inputData.getString(KEY_TRIGGER_SOURCE) ?: TRIGGER_PERIODIC

        fun recordAbsensi(outcome: SchedulerRunOutcome) {
            SchedulerRunRecorder.record(SchedulerConcern.ABSENSI, outcome, rawTrigger)
        }

        val isAttendanceAlreadyConfirmed = shouldSkipAttendanceCheck(
            todayDateString = todayDateString,
            cachedHomeData = cachedHomeData
        )

        fun recordCycleFailure(error: Throwable, mentorCheckIntended: Boolean = false) {
            val outcome = SchedulerRunRecorder.outcomeForFailure(error)
            // Kehadiran yang sudah lengkap tidak diperiksa pada putaran ini: kegagalan cek mentor
            // bukan kegagalan absensi, jadi baris absensi tetap "sudah lengkap".
            recordAbsensi(
                if (isAttendanceAlreadyConfirmed) SchedulerRunOutcome.SKIPPED_SETTLED else outcome
            )
            // Setelah cek mentor benar-benar berjalan, repository yang mencatat pending supaya
            // tidak ganda. Kalau putaran gagal sebelum itu, worker yang mencatat.
            if (!isAttendanceAlreadyConfirmed || mentorCheckIntended) {
                SchedulerRunRecorder.record(SchedulerConcern.PENDING_MENTOR, outcome, rawTrigger)
            }
        }

        if (!isAttendanceAlreadyConfirmed &&
            shouldSkipDuplicateAutoCheck(
                triggerSource = rawTrigger,
                currentTimeMillis = System.currentTimeMillis(),
                lastCheckMillis = lastCheckMillis
            )
        ) {
            Log.i(TAG, "Skipping duplicate automatic check (source=$rawTrigger, checked ${(System.currentTimeMillis() - lastCheckMillis) / 1000}s ago).")
            recordAbsensi(SchedulerRunOutcome.SKIPPED_DUPLICATE)
            SchedulerRunRecorder.record(
                SchedulerConcern.PENDING_MENTOR,
                SchedulerRunOutcome.SKIPPED_DUPLICATE,
                rawTrigger
            )
            AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
            return@withLock Result.success()
        }

        val lastMentorCheck = prefs?.getLastMentorCheckTimestamp() ?: 0L
        val mentorTtlMillis = AttendanceRepositoryImpl.mentorTtlMillis(settings)
        val isMentorDue = AttendanceRepositoryImpl.isMentorCheckDue(
            currentTimeMillis = System.currentTimeMillis(),
            lastCheckMillis = lastMentorCheck,
            ttlMillis = mentorTtlMillis
        )

        val shouldSkip = shouldSkipNetworkCheck(
            isAttendanceAlreadyConfirmed = isAttendanceAlreadyConfirmed,
            isMentorReminderEnabled = settings.mentorReminderEnabled,
            isMentorCheckDue = isMentorDue
        )

        fun absensiSuccessOutcome(): SchedulerRunOutcome =
            SchedulerRunTimeline.absensiOutcomeFor(
                isAttendanceAlreadyConfirmed = isAttendanceAlreadyConfirmed,
                networkSkipped = shouldSkip
            )

        val homeData: AttendanceHomeData?
        var pendingMentorCount: Int? = null
        var approvedMentorCount = 0

        if (shouldSkip) {
            Log.i(TAG, "Today's status settled ($todayDateString) and mentor check not due. Skipping network check to save battery.")
            homeData = cachedHomeData
            SchedulerRunRecorder.record(
                SchedulerConcern.PENDING_MENTOR,
                SchedulerRunOutcome.SKIPPED_NOT_DUE,
                rawTrigger
            )
        } else {
            val repository = try {
                MagangHubApp.instance.attendanceRepository
            } catch (e: Exception) {
                Log.e(TAG, "Failed to obtain AttendanceRepository instance", e)
                recordCycleFailure(e, mentorCheckIntended = true)
                return@withLock Result.retry()
            }

            val effectiveTrigger = if (isAttendanceAlreadyConfirmed && isMentorDue && rawTrigger == TRIGGER_PERIODIC) {
                TRIGGER_MENTOR_PERIODIC
            } else {
                rawTrigger
            }

            val failureException: Throwable?
            if (isAttendanceAlreadyConfirmed) {
                Log.i(TAG, "Daily attendance settled ($todayDateString); running decoupled mentor review sync (trigger=$effectiveTrigger).")
                val mentorResult = repository.syncPendingMentorReviews(triggerSource = effectiveTrigger)
                failureException = mentorResult.exceptionOrNull()
                val mentorData = mentorResult.getOrNull()
                homeData = cachedHomeData
                pendingMentorCount = mentorData?.pendingCount
                approvedMentorCount = mentorData?.approvedCount ?: 0
            } else {
                val checkResult = repository.checkAttendance(forceRefresh = false, triggerSource = effectiveTrigger)
                failureException = checkResult.exceptionOrNull()
                val resultData = checkResult.getOrNull()
                homeData = resultData?.data
                pendingMentorCount = resultData?.pendingMentorReviewCount
                approvedMentorCount = resultData?.approvedMentorReviewCount ?: 0
            }

            if (failureException != null) {
                Log.e(TAG, "Background verification failed", failureException)

                if (failureException is RateLimitedException || failureException is ForbiddenException) {
                    val cooldownUntil = prefs?.getSsoCooldownUntil() ?: 0L
                    val resumeEpochMillis = if (failureException is RateLimitedException) {
                        maxOf(cooldownUntil, System.currentTimeMillis() + (failureException.retryAfterSeconds.coerceAtLeast(60L) * 1000L))
                    } else {
                        maxOf(cooldownUntil, System.currentTimeMillis() + 15 * 60_000L)
                    }
                    Log.w(TAG, "MagangHub/SSO blocked or rate limited (${failureException.javaClass.simpleName}). Cooldown until $resumeEpochMillis.")
                    if (settings.isEnabled) {
                        AttendanceAlarmScheduler.scheduleNextAlarm(appContext, overrideTriggerMillis = resumeEpochMillis)
                    }
                    recordCycleFailure(failureException)
                    return@withLock Result.success()
                }

                if (failureException is UnauthorizedSessionException && !AttendanceAlarmScheduler.isAuthAlertSentToday(appContext)) {
                    NotificationHelper.showSessionExpiredNotification(appContext)
                    AttendanceAlarmScheduler.setAuthAlertSent(appContext, true)
                }

                // Reschedule next alarm attempt
                AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
                AttendanceWidgetHelper.updateWidget(appContext)
                recordCycleFailure(failureException)
                return@withLock if (runAttemptCount >= 3) {
                    Log.w(TAG, "Verification failed after $runAttemptCount attempts. Abandoning worker retry.")
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        }

        // Mentor review reminder & approval verification
        if (settings.mentorReminderEnabled) {
            val pendingCount = pendingMentorCount?.takeIf { it >= 0 }
                ?: try {
                    MagangHubApp.instance.encryptedPreferences.getPendingMentorReviewCount()
                } catch (e2: Throwable) {
                    0
                }

            val approvedCount = approvedMentorCount
            if (approvedCount > 0) {
                Log.i(TAG, "Mentor approved $approvedCount logbook(s). Remaining: $pendingCount")
                NotificationHelper.showMentorApprovalNotification(
                    context = appContext,
                    approvedCount = approvedCount,
                    remainingPendingCount = pendingCount,
                    soundEnabled = settings.soundEnabled,
                    vibrationEnabled = settings.vibrationEnabled
                )
            }

            if (pendingCount < settings.mentorReviewThresholdDays) {
                NotificationHelper.cancelMentorReminder(appContext)
            } else {
                val nowMillis = System.currentTimeMillis()
                val lastMentorNotificationTime = AttendanceAlarmScheduler.getLastMentorReminderTimeMillis(appContext)

                if (AttendanceAlarmScheduler.shouldTriggerMentorReminder(
                        mentorReminderEnabled = settings.mentorReminderEnabled,
                        pendingCount = pendingCount,
                        thresholdDays = settings.mentorReviewThresholdDays,
                        snoozedUntil = settings.mentorSnoozedUntil,
                        lastMentorReminderTime = lastMentorNotificationTime,
                        repeatIntervalMinutes = settings.mentorRepeatIntervalMinutes,
                        currentTimeMillis = nowMillis
                    )
                ) {
                    Log.i(TAG, "Dispatching mentor review reminder (pendingCount=$pendingCount, threshold=${settings.mentorReviewThresholdDays})")
                    NotificationHelper.showMentorReviewReminderNotification(
                        context = appContext,
                        pendingCount = pendingCount,
                        thresholdDays = settings.mentorReviewThresholdDays,
                        soundEnabled = settings.soundEnabled,
                        vibrationEnabled = settings.vibrationEnabled
                    )
                    AttendanceAlarmScheduler.updateLastMentorReminderTimeMillis(appContext, nowMillis)
                }
            }
        }

        AttendanceWidgetHelper.updateWidget(appContext)

        if (homeData == null) {
            AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
            recordAbsensi(absensiSuccessOutcome())
            return@withLock Result.success()
        }

        Log.i(TAG, "Attendance check succeeded. Date: ${homeData.date}, HasAttendance: ${homeData.hasAttendance}")

        if (homeData.hasAttendance) {
            // Attendance is confirmed
            if (!AttendanceAlarmScheduler.isCongratulationsSentToday(appContext)) {
                NotificationHelper.showSuccessNotification(appContext)
                AttendanceAlarmScheduler.markCongratulationsSent(appContext)
            } else {
                NotificationHelper.cancelReminder(appContext)
            }
            AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
            recordAbsensi(absensiSuccessOutcome())
            return@withLock Result.success()
        }

        // Attendance NOT completed
        if (homeData.isHoliday || homeData.isScheduledOffDay) {
            Log.i(TAG, "Today is holiday or scheduled off-day. Skipping reminder.")
            NotificationHelper.cancelReminder(appContext)
            AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
            recordAbsensi(SchedulerRunOutcome.SKIPPED_HOLIDAY)
            return@withLock Result.success()
        }

        if (!homeData.activeInternship) {
            Log.i(TAG, "Internship inactive. Skipping reminder.")
            NotificationHelper.cancelReminder(appContext)
            AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
            recordAbsensi(SchedulerRunOutcome.SKIPPED_INACTIVE)
            return@withLock Result.success()
        }

        // Active workday & not attended yet: check if current hour is within spam reminder window
        val currentHour = nowWib.hour
        val isWithinWindow = currentHour >= settings.startHour && currentHour < settings.endHour && settings.isEnabled
        if (!isWithinWindow) {
            Log.i(TAG, "Current hour ($currentHour WIB) outside reminder window [${settings.startHour}-${settings.endHour}) or reminder disabled.")
            AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
            recordAbsensi(absensiSuccessOutcome())
            return@withLock Result.success()
        }

        val reminderCount = AttendanceAlarmScheduler.incrementDailyReminderCount(appContext)
        Log.i(TAG, "Dispatching spam reminder #$reminderCount at $currentTimeString WIB")

        NotificationHelper.showReminderNotification(
            context = appContext,
            soundEnabled = settings.soundEnabled,
            vibrationEnabled = settings.vibrationEnabled,
            intervalMinutes = settings.intervalMinutes
        )

        // Reschedule next exact alarm
        AttendanceAlarmScheduler.scheduleNextAlarm(appContext)
        recordAbsensi(absensiSuccessOutcome())
        Result.success()
    }
}

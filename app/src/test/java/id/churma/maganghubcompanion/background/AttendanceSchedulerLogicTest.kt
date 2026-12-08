package id.churma.maganghubcompanion.background

import id.churma.maganghubcompanion.data.model.AttendanceHomeData
import id.churma.maganghubcompanion.data.model.ReminderSettings
import id.churma.maganghubcompanion.data.repository.AttendanceRepositoryImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class AttendanceSchedulerLogicTest {

    private val zoneWib = ZoneId.of("Asia/Jakarta")

    @Test
    fun testWibTimezoneHandling() {
        val nowWib = ZonedDateTime.now(zoneWib)
        assertEquals("Asia/Jakarta", nowWib.zone.id)
    }

    @Test
    fun testNextAlarmCalculation_Before16Wib() {
        val today = LocalDate.of(2026, 11, 24)
        val morningTime = ZonedDateTime.of(today, LocalTime.of(9, 30), zoneWib)
        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30)

        val nextTrigger = AttendanceAlarmScheduler.calculateNextTriggerTime(morningTime, false, settings)

        assertEquals(16, nextTrigger.hour)
        assertEquals(0, nextTrigger.minute)
        assertEquals(today, nextTrigger.toLocalDate())
    }

    @Test
    fun testNextAlarmCalculation_InsideWindow() {
        val today = LocalDate.of(2026, 11, 24)
        val eveningTime = ZonedDateTime.of(today, LocalTime.of(17, 15), zoneWib)
        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30)

        val nextTrigger = AttendanceAlarmScheduler.calculateNextTriggerTime(eveningTime, false, settings)

        assertEquals(17, nextTrigger.hour)
        assertEquals(45, nextTrigger.minute)
        assertEquals(today, nextTrigger.toLocalDate())
    }

    @Test
    fun testNextAlarmCalculation_AttendedScheduleTomorrow() {
        val today = LocalDate.of(2026, 11, 24)
        val afternoonTime = ZonedDateTime.of(today, LocalTime.of(14, 0), zoneWib)
        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30)

        val nextTrigger = AttendanceAlarmScheduler.calculateNextTriggerTime(afternoonTime, true, settings)

        assertEquals(today.plusDays(1), nextTrigger.toLocalDate())
        assertEquals(16, nextTrigger.hour)
        assertEquals(0, nextTrigger.minute)
    }

    @Test
    fun testNextAlarmCalculation_EndOfWindowRollsToTomorrow() {
        val today = LocalDate.of(2026, 11, 24)
        val lateNightTime = ZonedDateTime.of(today, LocalTime.of(23, 45), zoneWib)
        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30)

        val nextTrigger = AttendanceAlarmScheduler.calculateNextTriggerTime(lateNightTime, false, settings)

        assertEquals(today.plusDays(1), nextTrigger.toLocalDate())
        assertEquals(16, nextTrigger.hour)
        assertEquals(0, nextTrigger.minute)
    }

    @Test
    fun testNextAlarmCalculation_WithJitter() {
        val today = LocalDate.of(2026, 11, 24)
        val eveningTime = ZonedDateTime.of(today, LocalTime.of(17, 0), zoneWib)
        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30)

        // Positive jitter (+2 minutes -> 32 minute interval)
        val triggerPos = AttendanceAlarmScheduler.calculateNextTriggerTime(
            nowWib = eveningTime,
            hasAttendedToday = false,
            settings = settings,
            jitterMinutes = 2
        )
        assertEquals(17, triggerPos.hour)
        assertEquals(32, triggerPos.minute)

        // Negative jitter (-3 minutes -> 27 minute interval)
        val triggerNeg = AttendanceAlarmScheduler.calculateNextTriggerTime(
            nowWib = eveningTime,
            hasAttendedToday = false,
            settings = settings,
            jitterMinutes = -3
        )
        assertEquals(17, triggerNeg.hour)
        assertEquals(27, triggerNeg.minute)
    }

    @Test
    fun testNextAlarmCalculation_WithDeviceSeedBeforeStartHour() {
        val today = LocalDate.of(2026, 11, 24)
        val morningTime = ZonedDateTime.of(today, LocalTime.of(10, 0), zoneWib)
        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30)

        val triggerSeed = AttendanceAlarmScheduler.calculateNextTriggerTime(
            nowWib = morningTime,
            hasAttendedToday = false,
            settings = settings,
            deviceSeedMinutes = 5
        )
        assertEquals(16, triggerSeed.hour)
        assertEquals(5, triggerSeed.minute)
    }

    @Test
    fun testNextAlarmCalculation_ClampedJitterAndSeed() {
        val today = LocalDate.of(2026, 11, 24)
        val morningTime = ZonedDateTime.of(today, LocalTime.of(8, 0), zoneWib)
        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30)

        // Device seed > 7 should clamp to 7
        val triggerClampedSeed = AttendanceAlarmScheduler.calculateNextTriggerTime(
            nowWib = morningTime,
            hasAttendedToday = false,
            settings = settings,
            deviceSeedMinutes = 20
        )
        assertEquals(16, triggerClampedSeed.hour)
        assertEquals(7, triggerClampedSeed.minute)
    }

    @Test
    fun testShouldTriggerMentorReminder_DisabledInSettings() {
        val shouldTrigger = AttendanceAlarmScheduler.shouldTriggerMentorReminder(
            mentorReminderEnabled = false,
            pendingCount = 6,
            thresholdDays = 5,
            snoozedUntil = 0L,
            lastMentorReminderTime = 0L,
            repeatIntervalMinutes = 180,
            currentTimeMillis = 1000000L
        )
        assertFalse(shouldTrigger)
    }

    @Test
    fun testShouldTriggerMentorReminder_BelowThreshold() {
        val shouldTrigger = AttendanceAlarmScheduler.shouldTriggerMentorReminder(
            mentorReminderEnabled = true,
            pendingCount = 4,
            thresholdDays = 5,
            snoozedUntil = 0L,
            lastMentorReminderTime = 0L,
            repeatIntervalMinutes = 180,
            currentTimeMillis = 1000000L
        )
        assertFalse(shouldTrigger)
    }

    @Test
    fun testShouldTriggerMentorReminder_AtOrAboveThreshold() {
        val shouldTrigger = AttendanceAlarmScheduler.shouldTriggerMentorReminder(
            mentorReminderEnabled = true,
            pendingCount = 5,
            thresholdDays = 5,
            snoozedUntil = 0L,
            lastMentorReminderTime = 0L,
            repeatIntervalMinutes = 180,
            currentTimeMillis = 1000000L
        )
        assertTrue(shouldTrigger)
    }

    @Test
    fun testShouldTriggerMentorReminder_ActiveSnoozeSuppressesNotification() {
        val now = 1000000L
        val activeSnooze = now + (24 * 60 * 60 * 1000L) // Snoozed 24h into future

        val shouldTrigger = AttendanceAlarmScheduler.shouldTriggerMentorReminder(
            mentorReminderEnabled = true,
            pendingCount = 7,
            thresholdDays = 5,
            snoozedUntil = activeSnooze,
            lastMentorReminderTime = 0L,
            repeatIntervalMinutes = 180,
            currentTimeMillis = now
        )
        assertFalse(shouldTrigger)
    }

    @Test
    fun testShouldTriggerMentorReminder_ExpiredSnoozeAllowsNotification() {
        val now = 2000000L
        val expiredSnooze = now - 1000L // Snooze ended in past

        val shouldTrigger = AttendanceAlarmScheduler.shouldTriggerMentorReminder(
            mentorReminderEnabled = true,
            pendingCount = 7,
            thresholdDays = 5,
            snoozedUntil = expiredSnooze,
            lastMentorReminderTime = 0L,
            repeatIntervalMinutes = 180,
            currentTimeMillis = now
        )
        assertTrue(shouldTrigger)
    }

    @Test
    fun testShouldTriggerMentorReminder_RepeatIntervalThrottling() {
        val lastReminderTime = 1000000L
        val intervalMinutes = 180 // 3 hours
        val intervalMillis = intervalMinutes * 60 * 1000L

        // Before interval expires (e.g. 2 hours after last reminder)
        val beforeInterval = lastReminderTime + (120 * 60 * 1000L)
        val shouldTriggerBefore = AttendanceAlarmScheduler.shouldTriggerMentorReminder(
            mentorReminderEnabled = true,
            pendingCount = 6,
            thresholdDays = 5,
            snoozedUntil = 0L,
            lastMentorReminderTime = lastReminderTime,
            repeatIntervalMinutes = intervalMinutes,
            currentTimeMillis = beforeInterval
        )
        assertFalse(shouldTriggerBefore)

        // Exactly when or after interval expires
        val afterInterval = lastReminderTime + intervalMillis
        val shouldTriggerAfter = AttendanceAlarmScheduler.shouldTriggerMentorReminder(
            mentorReminderEnabled = true,
            pendingCount = 6,
            thresholdDays = 5,
            snoozedUntil = 0L,
            lastMentorReminderTime = lastReminderTime,
            repeatIntervalMinutes = intervalMinutes,
            currentTimeMillis = afterInterval
        )
        assertTrue(shouldTriggerAfter)
    }

    @Test
    fun testShouldSkipAttendanceCheck_EarlyReturnWhenAttendedToday() {
        val today = "2026-11-26"
        val yesterday = "2026-11-25"

        // Today attended -> skip
        assertTrue(AttendanceCheckWorker.shouldSkipAttendanceCheck(today, today, true))

        // Today NOT attended yet -> do not skip (allows user daytime attendance sync)
        assertFalse(AttendanceCheckWorker.shouldSkipAttendanceCheck(today, today, false))

        // Yesterday attended, today not checked yet -> do not skip
        assertFalse(AttendanceCheckWorker.shouldSkipAttendanceCheck(today, yesterday, true))

        // Cached date null -> do not skip
        assertFalse(AttendanceCheckWorker.shouldSkipAttendanceCheck(today, null, true))
        assertFalse(AttendanceCheckWorker.shouldSkipAttendanceCheck(today, null, false))
    }

    @Test
    fun testShouldSkipNetworkCheck_ConsidersMentorDueState() {
        // Attendance confirmed, mentor reminder disabled -> skip network
        assertTrue(
            AttendanceCheckWorker.shouldSkipNetworkCheck(
                isAttendanceAlreadyConfirmed = true,
                isMentorReminderEnabled = false,
                isMentorCheckDue = true
            )
        )

        // Attendance confirmed, mentor reminder enabled but not due yet -> skip network
        assertTrue(
            AttendanceCheckWorker.shouldSkipNetworkCheck(
                isAttendanceAlreadyConfirmed = true,
                isMentorReminderEnabled = true,
                isMentorCheckDue = false
            )
        )

        // Attendance confirmed, mentor reminder enabled and check IS due -> DO NOT skip network (runs mentor sync)
        assertFalse(
            AttendanceCheckWorker.shouldSkipNetworkCheck(
                isAttendanceAlreadyConfirmed = true,
                isMentorReminderEnabled = true,
                isMentorCheckDue = true
            )
        )

        // Attendance NOT confirmed yet -> never skip network
        assertFalse(
            AttendanceCheckWorker.shouldSkipNetworkCheck(
                isAttendanceAlreadyConfirmed = false,
                isMentorReminderEnabled = true,
                isMentorCheckDue = false
            )
        )
        assertFalse(
            AttendanceCheckWorker.shouldSkipNetworkCheck(
                isAttendanceAlreadyConfirmed = false,
                isMentorReminderEnabled = false,
                isMentorCheckDue = false
            )
        )
    }

    @Test
    fun testShouldSkipAttendanceCheck_SkipsOnHolidayAndInactiveTodayOnly() {
        val today = "2026-12-06"
        val yesterday = "2026-12-05"

        // Holiday today -> skip attendance check (mentor sync runs separately if due)
        assertTrue(
            AttendanceCheckWorker.shouldSkipAttendanceCheck(
                todayDateString = today,
                cachedDate = today,
                cachedHasAttendance = false,
                cachedIsHolidayOrOff = true,
                cachedActiveInternship = true
            )
        )

        // Inactive internship today -> skip attendance check
        assertTrue(
            AttendanceCheckWorker.shouldSkipAttendanceCheck(
                todayDateString = today,
                cachedDate = today,
                cachedHasAttendance = false,
                cachedIsHolidayOrOff = false,
                cachedActiveInternship = false
            )
        )

        // Holiday yesterday -> do NOT skip today (new day rollover)
        assertFalse(
            AttendanceCheckWorker.shouldSkipAttendanceCheck(
                todayDateString = today,
                cachedDate = yesterday,
                cachedHasAttendance = false,
                cachedIsHolidayOrOff = true,
                cachedActiveInternship = true
            )
        )
    }

    @Test
    fun testMentorTtlMillis_FollowsUserIntervalWith60MinFloor() {
        assertEquals(60L * 60_000L, AttendanceRepositoryImpl.mentorTtlMillis(ReminderSettings(mentorRepeatIntervalMinutes = 15)))
        assertEquals(180L * 60_000L, AttendanceRepositoryImpl.mentorTtlMillis(ReminderSettings(mentorRepeatIntervalMinutes = 180)))
        assertEquals(360L * 60_000L, AttendanceRepositoryImpl.mentorTtlMillis(ReminderSettings(mentorRepeatIntervalMinutes = 360)))

        val lastCheck = 1_000_000L
        val sixHoursMs = AttendanceRepositoryImpl.mentorTtlMillis(ReminderSettings(mentorRepeatIntervalMinutes = 360))
        assertFalse(AttendanceRepositoryImpl.isMentorCheckDue(lastCheck + 4L * 3_600_000L, lastCheck, sixHoursMs))
        assertTrue(AttendanceRepositoryImpl.isMentorCheckDue(lastCheck + 6L * 3_600_000L, lastCheck, sixHoursMs))
    }

    @Test
    fun testShouldSkipDuplicateAutoCheck_DeduplicatesAutomaticTriggersWithinWindowOnly() {
        val now = 1_700_000_000_000L
        val window = AttendanceCheckWorker.AUTO_CHECK_DEDUP_WINDOW_MS

        // Automatic triggers within dedup window -> skip
        assertTrue(
            AttendanceCheckWorker.shouldSkipDuplicateAutoCheck(
                triggerSource = AttendanceCheckWorker.TRIGGER_PERIODIC,
                currentTimeMillis = now,
                lastCheckMillis = now - 5_000L
            )
        )
        assertTrue(
            AttendanceCheckWorker.shouldSkipDuplicateAutoCheck(
                triggerSource = AttendanceCheckWorker.TRIGGER_ALARM,
                currentTimeMillis = now,
                lastCheckMillis = now - (window - 1L)
            )
        )
        assertTrue(
            AttendanceCheckWorker.shouldSkipDuplicateAutoCheck(
                triggerSource = AttendanceCheckWorker.TRIGGER_ALWAYS_ON,
                currentTimeMillis = now,
                lastCheckMillis = now
            )
        )

        // At or beyond dedup window -> do NOT skip
        assertFalse(
            AttendanceCheckWorker.shouldSkipDuplicateAutoCheck(
                triggerSource = AttendanceCheckWorker.TRIGGER_PERIODIC,
                currentTimeMillis = now,
                lastCheckMillis = now - window
            )
        )

        // Never checked before -> do NOT skip
        assertFalse(
            AttendanceCheckWorker.shouldSkipDuplicateAutoCheck(
                triggerSource = AttendanceCheckWorker.TRIGGER_ALARM,
                currentTimeMillis = now,
                lastCheckMillis = 0L
            )
        )

        // User-initiated triggers -> never skipped by auto dedup
        assertFalse(
            AttendanceCheckWorker.shouldSkipDuplicateAutoCheck(
                triggerSource = AttendanceCheckWorker.TRIGGER_MANUAL,
                currentTimeMillis = now,
                lastCheckMillis = now - 1_000L
            )
        )
        assertFalse(
            AttendanceCheckWorker.shouldSkipDuplicateAutoCheck(
                triggerSource = AttendanceCheckWorker.TRIGGER_NOTIFICATION,
                currentTimeMillis = now,
                lastCheckMillis = now - 1_000L
            )
        )
    }
}

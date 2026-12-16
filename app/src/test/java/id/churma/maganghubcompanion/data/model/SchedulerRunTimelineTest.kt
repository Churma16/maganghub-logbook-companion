package id.churma.maganghubcompanion.data.model

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import id.churma.maganghubcompanion.data.api.ForbiddenException
import id.churma.maganghubcompanion.data.api.KemnakerAuthException
import id.churma.maganghubcompanion.data.api.RateLimitedException
import id.churma.maganghubcompanion.data.api.UnauthorizedSessionException
import id.churma.maganghubcompanion.util.SchedulerRunRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulerRunTimelineTest {

    private val today: LocalDate = LocalDate.of(2026, 5, 20)

    private fun wibMillis(
        hour: Int,
        minute: Int = 0,
        dayOffset: Long = 0L
    ): Long = ZonedDateTime.of(today.plusDays(dayOffset), LocalTime.of(hour, minute), SchedulerRunTimeline.ZONE_WIB)
        .toInstant()
        .toEpochMilli()

    private fun todayNoon(): Long = wibMillis(hour = 12)

    private fun event(
        timestampMillis: Long,
        concern: SchedulerConcern = SchedulerConcern.ABSENSI,
        outcome: SchedulerRunOutcome = SchedulerRunOutcome.RAN
    ) = SchedulerRunEvent(timestampMillis, concern, outcome, "alarm")

    @Test
    fun `window bounds keeps default afternoon window`() {
        val window = SchedulerRunTimeline.windowBoundsMinutes(startHour = 16, endHour = 24)

        assertEquals(960, window.first)
        assertEquals(1440, window.last)
    }

    @Test
    fun `window bounds clamps to twelve hours`() {
        val window = SchedulerRunTimeline.windowBoundsMinutes(startHour = 8, endHour = 24)

        assertEquals(720, window.first)
        assertEquals(1440, window.last)
    }

    @Test
    fun `fraction within window is continuous`() {
        val window = SchedulerRunTimeline.windowBoundsMinutes(16, 24)

        val atTwenty = SchedulerRunTimeline.fractionWithinWindow(wibMillis(20), window.first, window.last)
        val atMidnight = SchedulerRunTimeline.fractionWithinWindow(wibMillis(23, 59), window.first, window.last)

        assertEquals(0.5f, atTwenty ?: -1f, 0.001f)
        assertTrue((atMidnight ?: 0f) > 0.99f)
    }

    @Test
    fun `fraction within window rejects events outside the window`() {
        val window = SchedulerRunTimeline.windowBoundsMinutes(16, 24)

        assertNull(SchedulerRunTimeline.fractionWithinWindow(wibMillis(9), window.first, window.last))
    }

    @Test
    fun `cluster merges nearby events and splits far ones`() {
        val events = listOf(
            event(wibMillis(20, 0), outcome = SchedulerRunOutcome.RAN),
            event(wibMillis(20, 2), outcome = SchedulerRunOutcome.FAILED_NETWORK),
            event(wibMillis(20, 30), outcome = SchedulerRunOutcome.SKIPPED_NOT_DUE)
        )

        val clusters = SchedulerRunTimeline.clusterEvents(events)

        assertEquals(2, clusters.size)
        assertEquals(2, clusters[0].count)
        assertEquals(SchedulerRunOutcome.FAILED_NETWORK, clusters[0].outcome)
        assertEquals(SchedulerRunOutcome.SKIPPED_NOT_DUE, clusters[1].outcome)
    }

    @Test
    fun `cluster returns empty for no events`() {
        assertTrue(SchedulerRunTimeline.clusterEvents(emptyList()).isEmpty())
    }

    @Test
    fun `worst outcome wins`() {
        val outcome = SchedulerRunTimeline.worstOf(
            listOf(
                SchedulerRunOutcome.SKIPPED_SETTLED,
                SchedulerRunOutcome.RAN,
                SchedulerRunOutcome.REFRESHED,
                SchedulerRunOutcome.FAILED_AUTH
            )
        )

        assertEquals(SchedulerRunOutcome.FAILED_AUTH, outcome)
    }

    @Test
    fun `glyph reflects outcome group`() {
        assertEquals("\u25CF", SchedulerRunTimeline.glyphFor(SchedulerRunOutcome.RAN))
        assertEquals("\u25D1", SchedulerRunTimeline.glyphFor(SchedulerRunOutcome.REFRESHED))
        assertEquals("\u25CB", SchedulerRunTimeline.glyphFor(SchedulerRunOutcome.SKIPPED_HOLIDAY))
        assertEquals("\u2715", SchedulerRunTimeline.glyphFor(SchedulerRunOutcome.FAILED_COOLDOWN))
    }

    @Test
    fun `every outcome has a glyph and a description`() {
        SchedulerRunOutcome.values().forEach { outcome ->
            assertTrue("glyph kosong untuk $outcome", SchedulerRunTimeline.glyphFor(outcome).isNotEmpty())
            assertTrue(
                "deskripsi kosong untuk $outcome",
                SchedulerRunTimeline.descriptionFor(outcome).isNotEmpty()
            )
        }
        assertEquals(
            "\u25CB",
            SchedulerRunTimeline.glyphFor(SchedulerRunOutcome.SKIPPED_DUPLICATE)
        )
        assertEquals("\u2715", SchedulerRunTimeline.glyphFor(SchedulerRunOutcome.FAILED_AUTH))
    }

    @Test
    fun `window bounds never leaves the day`() {
        val tooEarly = SchedulerRunTimeline.windowBoundsMinutes(startHour = -5, endHour = 30)

        assertTrue(tooEarly.first >= 0)
        assertTrue(tooEarly.last <= SchedulerRunTimeline.MINUTES_PER_DAY)
        assertEquals(SchedulerRunTimeline.MAX_WINDOW_HOURS * 60, tooEarly.last - tooEarly.first)
    }

    @Test
    fun `next trigger follows armed alarm for attendance and session`() {
        val armed = wibMillis(21)

        assertEquals(
            armed,
            SchedulerRunTimeline.nextTriggerFor(
                SchedulerConcern.ABSENSI,
                armedTriggerMillis = armed,
                lastMentorCheckMillis = 0L,
                mentorTtlMillis = 3_600_000L
            )
        )
        assertEquals(
            armed,
            SchedulerRunTimeline.nextTriggerFor(
                SchedulerConcern.SESI,
                armedTriggerMillis = armed,
                lastMentorCheckMillis = 0L,
                mentorTtlMillis = 3_600_000L
            )
        )
    }

    @Test
    fun `pending planned dot only appears when ttl is due at next alarm`() {
        val armed = wibMillis(21)
        val ttl = 3 * 60 * 60 * 1000L

        val notDue = SchedulerRunTimeline.nextTriggerFor(
            SchedulerConcern.PENDING_MENTOR,
            armedTriggerMillis = armed,
            lastMentorCheckMillis = wibMillis(19),
            mentorTtlMillis = ttl
        )
        val due = SchedulerRunTimeline.nextTriggerFor(
            SchedulerConcern.PENDING_MENTOR,
            armedTriggerMillis = armed,
            lastMentorCheckMillis = wibMillis(17),
            mentorTtlMillis = ttl
        )

        assertNull(notDue)
        assertEquals(armed, due)
    }

    @Test
    fun `next trigger is null when no alarm is armed`() {
        assertNull(
            SchedulerRunTimeline.nextTriggerFor(
                SchedulerConcern.ABSENSI,
                armedTriggerMillis = 0L,
                lastMentorCheckMillis = 0L,
                mentorTtlMillis = 0L
            )
        )
    }

    @Test
    fun `retain keeps three days and drops older events`() {
        val now = wibMillis(12)
        val events = listOf(
            event(wibMillis(9, dayOffset = -4)),
            event(wibMillis(9, dayOffset = -2)),
            event(wibMillis(9, dayOffset = -1)),
            event(wibMillis(10))
        )

        val kept = SchedulerRunTimeline.retainRecent(events, now)

        assertEquals(3, kept.size)
        assertEquals(wibMillis(9, dayOffset = -2), kept.first().timestampMillis)
    }

    @Test
    fun `today events drop other days`() {
        val events = listOf(
            event(wibMillis(9, dayOffset = -1)),
            event(wibMillis(10)),
            event(wibMillis(11))
        )

        val todayEvents = SchedulerRunTimeline.todayEvents(events, todayNoon())

        assertEquals(2, todayEvents.size)
    }

    @Test
    fun `same wib day compares calendar day not elapsed time`() {
        assertTrue(SchedulerRunTimeline.isSameWibDay(wibMillis(0, 5), wibMillis(23, 55)))
        assertTrue(!SchedulerRunTimeline.isSameWibDay(wibMillis(23, 55), wibMillis(0, 5, dayOffset = 1)))
    }

    @Test
    fun `absensi outcome is skipped when attendance already settled`() {
        assertEquals(
            SchedulerRunOutcome.SKIPPED_SETTLED,
            SchedulerRunTimeline.absensiOutcomeFor(
                isAttendanceAlreadyConfirmed = true,
                networkSkipped = false
            )
        )
        assertEquals(
            SchedulerRunOutcome.SKIPPED_SETTLED,
            SchedulerRunTimeline.absensiOutcomeFor(
                isAttendanceAlreadyConfirmed = false,
                networkSkipped = true
            )
        )
        assertEquals(
            SchedulerRunOutcome.RAN,
            SchedulerRunTimeline.absensiOutcomeFor(
                isAttendanceAlreadyConfirmed = false,
                networkSkipped = false
            )
        )
    }

    @Test
    fun `only scheduler triggers reach the ledger`() {
        assertTrue(SchedulerRunRecorder.isSchedulerTrigger("alarm"))
        assertTrue(SchedulerRunRecorder.isSchedulerTrigger("periodic"))
        assertTrue(SchedulerRunRecorder.isSchedulerTrigger("always_on"))
        assertTrue(SchedulerRunRecorder.isSchedulerTrigger(null))
        assertTrue(!SchedulerRunRecorder.isSchedulerTrigger("manual"))
        assertTrue(!SchedulerRunRecorder.isSchedulerTrigger("app_launch"))
        assertTrue(!SchedulerRunRecorder.isSchedulerTrigger("widget"))
        assertTrue(!SchedulerRunRecorder.isSchedulerTrigger("login"))
    }

    @Test
    fun `failure outcome maps auth, cooldown, and network separately`() {
        assertEquals(
            SchedulerRunOutcome.FAILED_AUTH,
            SchedulerRunRecorder.outcomeForFailure(UnauthorizedSessionException())
        )
        assertEquals(
            SchedulerRunOutcome.FAILED_AUTH,
            SchedulerRunRecorder.outcomeForFailure(KemnakerAuthException("kredensial salah"))
        )
        assertEquals(
            SchedulerRunOutcome.FAILED_COOLDOWN,
            SchedulerRunRecorder.outcomeForFailure(RateLimitedException(retryAfterSeconds = 600L))
        )
        assertEquals(
            SchedulerRunOutcome.FAILED_COOLDOWN,
            SchedulerRunRecorder.outcomeForFailure(ForbiddenException())
        )
        assertEquals(
            SchedulerRunOutcome.FAILED_NETWORK,
            SchedulerRunRecorder.outcomeForFailure(IllegalStateException("koneksi putus"))
        )
    }
}

package id.churma.maganghubcompanion.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.ZoneId
import java.time.ZonedDateTime

class ActivityLogTest {

    private val wib = ZoneId.of("Asia/Jakarta")

    private fun wibMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long {
        return ZonedDateTime.of(year, month, day, hour, minute, second, 0, wib).toInstant().toEpochMilli()
    }

    private fun sampleEntry(
        ts: Long,
        category: ActivityLogCategory = ActivityLogCategory.STATUS_CHECK,
        level: ActivityLogLevel = ActivityLogLevel.INFO,
        eventCode: String = "status.check",
        rawDetails: String = "source=auto result=incomplete"
    ) = ActivityLogEntry(
        timestampMillis = ts,
        category = category,
        level = level,
        title = "Cek status otomatis",
        subtitle = "Belum lengkap",
        eventCode = eventCode,
        rawDetails = rawDetails
    )

    @Test
    fun `pruneAndSort drops entries older than 7 days and sorts newest first`() {
        val now = wibMillis(2026, 12, 3, 21, 0)
        val within7Days = wibMillis(2026, 11, 27, 10, 0)
        val olderThan7Days = wibMillis(2026, 11, 25, 10, 0)
        val newer = wibMillis(2026, 12, 3, 20, 30)

        val result = ActivityLogFormatter.pruneAndSort(
            entries = listOf(
                sampleEntry(within7Days),
                sampleEntry(olderThan7Days),
                sampleEntry(newer)
            ),
            nowMillis = now
        )

        assertEquals(2, result.size)
        assertEquals(newer, result[0].timestampMillis)
        assertEquals(within7Days, result[1].timestampMillis)
    }

    @Test
    fun `pruneAndSort enforces maxEntries cap`() {
        val now = wibMillis(2026, 12, 3, 21, 0)
        val entries = (1..10).map { i -> sampleEntry(now - i * 1000L) }

        val result = ActivityLogFormatter.pruneAndSort(entries, nowMillis = now, maxEntries = 4)

        assertEquals(4, result.size)
        assertEquals(now - 1000L, result[0].timestampMillis)
        assertEquals(now - 4000L, result[3].timestampMillis)
    }

    @Test
    fun `filter separates status check, reminder, and error entries`() {
        val t = wibMillis(2026, 12, 3, 12, 0)
        val status = sampleEntry(t, ActivityLogCategory.STATUS_CHECK, ActivityLogLevel.INFO, "status.check")
        val reminder = sampleEntry(t - 1000, ActivityLogCategory.REMINDER, ActivityLogLevel.INFO, "reminder.sent")
        val error = sampleEntry(t - 2000, ActivityLogCategory.ERROR, ActivityLogLevel.ERROR, "monev.request")

        val all = listOf(status, reminder, error)
        assertEquals(3, ActivityLogFormatter.filter(all, ActivityLogFilter.ALL).size)
        assertEquals(listOf(status), ActivityLogFormatter.filter(all, ActivityLogFilter.STATUS_CHECK))
        assertEquals(listOf(reminder), ActivityLogFormatter.filter(all, ActivityLogFilter.REMINDER))
        assertEquals(listOf(error), ActivityLogFormatter.filter(all, ActivityLogFilter.ERROR))
    }

    @Test
    fun `formatRawLogs produces header and aligned WIB log lines`() {
        val entries = listOf(
            sampleEntry(
                ts = wibMillis(2026, 12, 3, 21, 0, 2),
                category = ActivityLogCategory.REMINDER,
                level = ActivityLogLevel.INFO,
                eventCode = "reminder.sent",
                rawDetails = "type=daily status=incomplete"
            ),
            sampleEntry(
                ts = wibMillis(2026, 12, 3, 9, 12, 37),
                category = ActivityLogCategory.ERROR,
                level = ActivityLogLevel.ERROR,
                eventCode = "monev.request",
                rawDetails = "err=timeout"
            )
        )

        val formatted = ActivityLogFormatter.formatRawLogs(entries, appVersion = "0.5.0", zoneId = wib)
        val lines = formatted.lines()

        assertEquals("# MagangHub Logbook Companion v0.5.0", lines[0])
        assertEquals("2026-12-03 21:00:02 INFO  reminder.sent type=daily status=incomplete", lines[1])
        assertEquals("2026-12-03 09:12:37 ERROR monev.request err=timeout", lines[2])
    }

    @Test
    fun `groupLogsByDateLabel labels today, yesterday, and older dates`() {
        val now = wibMillis(2026, 12, 3, 21, 0)
        val todayEntry = sampleEntry(wibMillis(2026, 12, 3, 17, 0))
        val yesterdayEntry = sampleEntry(wibMillis(2026, 12, 2, 10, 0))
        val olderEntry = sampleEntry(wibMillis(2026, 11, 30, 8, 0))

        val grouped = ActivityLogFormatter.groupLogsByDateLabel(
            listOf(todayEntry, yesterdayEntry, olderEntry),
            nowMillis = now,
            zoneId = wib
        )

        assertEquals(3, grouped.size)
        assertEquals("HARI INI", grouped[0].first)
        assertEquals("KEMARIN", grouped[1].first)
        assertTrue(grouped[2].first.contains("30"))
    }

    @Test
    fun `sanitizeErrorDetail maps network exceptions cleanly`() {
        assertEquals("timeout", ActivityLogFormatter.sanitizeErrorDetail(SocketTimeoutException("Read timed out")))
        assertEquals("offline", ActivityLogFormatter.sanitizeErrorDetail(UnknownHostException("Unable to resolve host")))
        assertEquals("http=429", ActivityLogFormatter.sanitizeErrorDetail(RuntimeException("HTTP 429 Too Many Requests")))
        assertEquals("http=401", ActivityLogFormatter.sanitizeErrorDetail(RuntimeException("HTTP 401 Unauthorized")))
    }
}

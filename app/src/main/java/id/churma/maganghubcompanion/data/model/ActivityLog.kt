package id.churma.maganghubcompanion.data.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ActivityLogCategory {
    STATUS_CHECK,
    REMINDER,
    ERROR
}

enum class ActivityLogFilter(val label: String) {
    ALL("Semua"),
    STATUS_CHECK("Cek status"),
    REMINDER("Pengingat"),
    ERROR("Error")
}

enum class ActivityLogLevel {
    INFO,
    ERROR
}

data class ActivityLogEntry(
    val timestampMillis: Long,
    val category: ActivityLogCategory,
    val level: ActivityLogLevel,
    val title: String,
    val subtitle: String,
    val eventCode: String,
    val rawDetails: String = ""
)

object ActivityLogFormatter {
    const val RETENTION_DAYS = 7L
    const val MAX_ENTRIES = 500
    private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
    val WIB_ZONE: ZoneId = ZoneId.of("Asia/Jakarta")

    private val rawTimestampFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val dateHeaderFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale("id", "ID"))

    fun pruneAndSort(
        entries: List<ActivityLogEntry>,
        nowMillis: Long,
        retentionDays: Long = RETENTION_DAYS,
        maxEntries: Int = MAX_ENTRIES
    ): List<ActivityLogEntry> {
        val cutoffMillis = nowMillis - (retentionDays * MILLIS_PER_DAY)
        return entries
            .asSequence()
            .filter { it.timestampMillis >= cutoffMillis && it.timestampMillis <= nowMillis + 60_000L }
            .sortedByDescending { it.timestampMillis }
            .take(maxEntries)
            .toList()
    }

    fun filter(entries: List<ActivityLogEntry>, filter: ActivityLogFilter): List<ActivityLogEntry> {
        return when (filter) {
            ActivityLogFilter.ALL -> entries
            ActivityLogFilter.STATUS_CHECK -> entries.filter { it.category == ActivityLogCategory.STATUS_CHECK }
            ActivityLogFilter.REMINDER -> entries.filter { it.category == ActivityLogCategory.REMINDER }
            ActivityLogFilter.ERROR -> entries.filter {
                it.category == ActivityLogCategory.ERROR || it.level == ActivityLogLevel.ERROR
            }
        }
    }

    fun formatRawLogs(
        entries: List<ActivityLogEntry>,
        appVersion: String,
        zoneId: ZoneId = WIB_ZONE
    ): String {
        val header = "# MagangHub Logbook Companion v${appVersion.removePrefix("v")}"
        if (entries.isEmpty()) {
            return "$header\n# Belum ada aktivitas tercatat"
        }
        val lines = entries.map { entry ->
            val ts = Instant.ofEpochMilli(entry.timestampMillis).atZone(zoneId).format(rawTimestampFormatter)
            val lvl = if (entry.level == ActivityLogLevel.ERROR) "ERROR" else "INFO "
            val detailSuffix = if (entry.rawDetails.isNotBlank()) " ${entry.rawDetails.trim()}" else ""
            "$ts $lvl ${entry.eventCode}$detailSuffix"
        }
        return (listOf(header) + lines).joinToString("\n")
    }

    fun groupLogsByDateLabel(
        entries: List<ActivityLogEntry>,
        nowMillis: Long,
        zoneId: ZoneId = WIB_ZONE
    ): List<Pair<String, List<ActivityLogEntry>>> {
        if (entries.isEmpty()) return emptyList()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        val yesterday = today.minusDays(1)

        val grouped = LinkedHashMap<LocalDate, MutableList<ActivityLogEntry>>()
        for (entry in entries) {
            val date = Instant.ofEpochMilli(entry.timestampMillis).atZone(zoneId).toLocalDate()
            grouped.getOrPut(date) { mutableListOf() }.add(entry)
        }

        return grouped.entries.map { (date, items) ->
            val label = when (date) {
                today -> "HARI INI"
                yesterday -> "KEMARIN"
                else -> date.format(dateHeaderFormatter).uppercase(Locale("id", "ID"))
            }
            label to items.toList()
        }
    }

    fun formatTime(timestampMillis: Long, zoneId: ZoneId = WIB_ZONE): String {
        return Instant.ofEpochMilli(timestampMillis).atZone(zoneId).format(timeFormatter)
    }

    fun sanitizeErrorDetail(error: Throwable?): String {
        val raw = error?.message?.trim().orEmpty()
        return when {
            raw.contains("timeout", ignoreCase = true) || error is java.net.SocketTimeoutException -> "timeout"
            raw.contains("Unable to resolve host", ignoreCase = true) || error is java.net.UnknownHostException -> "offline"
            error is id.churma.maganghubcompanion.data.api.RateLimitedException || raw.contains("429") -> "http=429"
            error is id.churma.maganghubcompanion.data.api.ForbiddenException || raw.contains("403") -> "http=403"
            raw.contains("401") -> "http=401"
            raw.contains("500") || raw.contains("502") || raw.contains("503") -> "server_error"
            raw.isNotBlank() -> raw.replace("\n", " ").take(60)
            error != null -> error.javaClass.simpleName
            else -> "unknown"
        }
    }
}

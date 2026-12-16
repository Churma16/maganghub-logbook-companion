package id.churma.maganghubcompanion.data.model

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Concern (jenis pengecekan) yang dicatat pada ledger putaran scheduler.
 */
enum class SchedulerConcern(val label: String) {
    ABSENSI("Absensi"),
    PENDING_MENTOR("Pending"),
    SESI("Sesi")
}

/**
 * Hasil satu putaran pengecekan. Nama diawali sesuai kelompoknya agar
 * pengelompokan cukup dicek dari namanya.
 */
enum class SchedulerRunOutcome {
    RAN,
    REFRESHED,
    SKIPPED_DUPLICATE,
    SKIPPED_SETTLED,
    SKIPPED_HOLIDAY,
    SKIPPED_INACTIVE,
    SKIPPED_NOT_DUE,
    FAILED_COOLDOWN,
    FAILED_NETWORK,
    FAILED_AUTH;

    val isFailure: Boolean
        get() = name.startsWith("FAILED")

    val isSkipped: Boolean
        get() = name.startsWith("SKIPPED")
}

/**
 * Catatan append-only satu kejadian putaran scheduler.
 */
data class SchedulerRunEvent(
    val timestampMillis: Long,
    val concern: SchedulerConcern,
    val outcome: SchedulerRunOutcome,
    val triggerSource: String? = null
)

/**
 * Satu totol pada garis waktu: pusat waktu, outcome terburuk, dan jumlah kejadian yang diwakili.
 */
data class SchedulerRunCluster(
    val centerMillis: Long,
    val outcome: SchedulerRunOutcome,
    val count: Int
)

/**
 * Seluruh perhitungan tampilan garis waktu scheduler. Fungsi murni agar bisa diuji
 * tanpa Android dan tanpa jam sistem.
 */
object SchedulerRunTimeline {
    const val RETENTION_DAYS = 3L
    const val MAX_EVENTS = 2000
    const val MINUTES_PER_DAY = 1440
    const val MAX_WINDOW_HOURS = 12
    private const val MILLIS_PER_DAY = 86_400_000f
    private const val DEFAULT_MAX_GAP_MILLIS = 10L * 60L * 1000L

    val ZONE_WIB: ZoneId = ZoneId.of("Asia/Jakarta")

    private val clockFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm", Locale("id", "ID"))

    /**
     * Jendela potret dalam menit, inklusif pada kedua ujung.
     * Bila lebih lebar dari 12 jam, dipotong menjadi 12 jam terakhir yang berakhir di [endHour].
     */
    fun windowBoundsMinutes(startHour: Int, endHour: Int): IntRange {
        val endMinute = endHour.coerceIn(1, 24) * 60
        val startMinute = startHour.coerceIn(0, 23) * 60
        return maxOf(startMinute, endMinute - MAX_WINDOW_HOURS * 60)..endMinute
    }

    fun minuteOfDay(timestampMillis: Long): Int =
        zonedOf(timestampMillis).let { it.hour * 60 + it.minute }

    /**
     * Posisi dalam satu hari penuh, 0.0 sampai 1.0. Dipakai tampilan landscape 00:00-24:00.
     */
    fun fractionOfDay(timestampMillis: Long): Float {
        val zoned = zonedOf(timestampMillis)
        val millisOfDay = (zoned.hour * 3600L + zoned.minute * 60L + zoned.second) * 1000L +
            zoned.nano / 1_000_000L
        return (millisOfDay / MILLIS_PER_DAY).coerceIn(0f, 1f)
    }

    /**
     * Posisi relatif di dalam jendela tampilan, atau null bila kejadian berada di luar jendela.
     */
    fun fractionWithinWindow(
        timestampMillis: Long,
        windowStartMinute: Int,
        windowEndMinute: Int
    ): Float? {
        val dayFraction = fractionOfDay(timestampMillis)
        val startFraction = windowStartMinute / MINUTES_PER_DAY.toFloat()
        val endFraction = windowEndMinute / MINUTES_PER_DAY.toFloat()
        if (dayFraction < startFraction || dayFraction > endFraction) return null
        val span = (endFraction - startFraction).coerceAtLeast(1f / MINUTES_PER_DAY)
        return ((dayFraction - startFraction) / span).coerceIn(0f, 1f)
    }

    fun todayEvents(
        events: List<SchedulerRunEvent>,
        nowMillis: Long
    ): List<SchedulerRunEvent> {
        val today = zonedOf(nowMillis).toLocalDate()
        return events.filter { zonedOf(it.timestampMillis).toLocalDate() == today }
    }

    fun isSameWibDay(firstMillis: Long, secondMillis: Long): Boolean =
        zonedOf(firstMillis).toLocalDate() == zonedOf(secondMillis).toLocalDate()

    /**
     * Menyisakan [RETENTION_DAYS] hari terakhir dan paling banyak [MAX_EVENTS] kejadian.
     */
    fun retainRecent(
        events: List<SchedulerRunEvent>,
        nowMillis: Long
    ): List<SchedulerRunEvent> {
        val oldestKeptMillis = zonedOf(nowMillis)
            .toLocalDate()
            .minusDays(RETENTION_DAYS - 1)
            .atStartOfDay(ZONE_WIB)
            .toInstant()
            .toEpochMilli()
        return events.filter { it.timestampMillis >= oldestKeptMillis }.takeLast(MAX_EVENTS)
    }

    fun glyphFor(outcome: SchedulerRunOutcome): String = when {
        outcome.isFailure -> "\u2715"
        outcome == SchedulerRunOutcome.REFRESHED -> "\u25D1"
        outcome.isSkipped -> "\u25CB"
        else -> "\u25CF"
    }

    fun descriptionFor(outcome: SchedulerRunOutcome): String = when (outcome) {
        SchedulerRunOutcome.RAN -> "jalan"
        SchedulerRunOutcome.REFRESHED -> "sesi diperbarui"
        SchedulerRunOutcome.SKIPPED_DUPLICATE -> "dilewati, duplikat"
        SchedulerRunOutcome.SKIPPED_SETTLED -> "dilewati, status sudah lengkap"
        SchedulerRunOutcome.SKIPPED_HOLIDAY -> "dilewati, libur"
        SchedulerRunOutcome.SKIPPED_INACTIVE -> "dilewati, magang tidak aktif"
        SchedulerRunOutcome.SKIPPED_NOT_DUE -> "dilewati, belum jatuh tempo"
        SchedulerRunOutcome.FAILED_COOLDOWN -> "gagal, kena batas akses"
        SchedulerRunOutcome.FAILED_NETWORK -> "gagal, jaringan"
        SchedulerRunOutcome.FAILED_AUTH -> "gagal, sesi"
    }

    fun severity(outcome: SchedulerRunOutcome): Int = when {
        outcome.isFailure -> 3
        outcome == SchedulerRunOutcome.REFRESHED -> 2
        outcome == SchedulerRunOutcome.RAN -> 1
        else -> 0
    }

    fun worstOf(outcomes: List<SchedulerRunOutcome>): SchedulerRunOutcome =
        outcomes.maxByOrNull { severity(it) } ?: SchedulerRunOutcome.RAN

    /**
     * Outcome baris absensi untuk putaran yang tidak gagal. Kehadiran yang sudah lengkap
     * tidak diperiksa ulang, termasuk ketika putaran itu hanya menjalankan cek mentor.
     */
    fun absensiOutcomeFor(
        isAttendanceAlreadyConfirmed: Boolean,
        networkSkipped: Boolean
    ): SchedulerRunOutcome =
        if (isAttendanceAlreadyConfirmed || networkSkipped) {
            SchedulerRunOutcome.SKIPPED_SETTLED
        } else {
            SchedulerRunOutcome.RAN
        }

    /**
     * Menggabungkan kejadian yang berdekatan (di bawah [maxGapMillis]) menjadi satu totol.
     */
    fun clusterEvents(
        events: List<SchedulerRunEvent>,
        maxGapMillis: Long = DEFAULT_MAX_GAP_MILLIS
    ): List<SchedulerRunCluster> {
        if (events.isEmpty()) return emptyList()
        val sorted = events.sortedBy { it.timestampMillis }
        val clusters = mutableListOf<SchedulerRunCluster>()
        var bucket = mutableListOf(sorted.first())

        for (event in sorted.drop(1)) {
            if (event.timestampMillis - bucket.last().timestampMillis < maxGapMillis) {
                bucket.add(event)
            } else {
                clusters.add(bucket.toCluster())
                bucket = mutableListOf(event)
            }
        }
        clusters.add(bucket.toCluster())
        return clusters
    }

    private fun List<SchedulerRunEvent>.toCluster(): SchedulerRunCluster = SchedulerRunCluster(
        centerMillis = map { it.timestampMillis }.average().toLong(),
        outcome = worstOf(map { it.outcome }),
        count = size
    )

    /**
     * Waktu rencana berikutnya per concern. Baris pending hanya punya rencana bila TTL-nya
     * sudah lewat saat alarm berikutnya berbunyi, karena putaran itu baru ikut cek pending.
     */
    fun nextTriggerFor(
        concern: SchedulerConcern,
        armedTriggerMillis: Long,
        lastMentorCheckMillis: Long,
        mentorTtlMillis: Long
    ): Long? {
        if (armedTriggerMillis <= 0L) return null
        return when (concern) {
            SchedulerConcern.ABSENSI,
            SchedulerConcern.SESI -> armedTriggerMillis

            SchedulerConcern.PENDING_MENTOR ->
                armedTriggerMillis.takeIf { lastMentorCheckMillis + mentorTtlMillis <= it }
        }
    }

    fun clockLabel(timestampMillis: Long): String =
        zonedOf(timestampMillis).format(clockFormatter)

    private fun zonedOf(timestampMillis: Long): ZonedDateTime =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(timestampMillis), ZONE_WIB)
}

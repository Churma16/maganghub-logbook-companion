package id.churma.maganghubcompanion.data.storage

import android.content.Context
import com.google.gson.Gson
import id.churma.maganghubcompanion.data.model.SchedulerConcern
import id.churma.maganghubcompanion.data.model.SchedulerRunEvent
import id.churma.maganghubcompanion.data.model.SchedulerRunOutcome
import id.churma.maganghubcompanion.data.model.SchedulerRunTimeline

/**
 * Penyimpanan ledger putaran scheduler. Berkas preferensi terpisah dari log aktivitas
 * karena retensi dan bentuk datanya berbeda.
 *
 * Semua operasi diserialkan dengan satu lock proses: penulisan berasal dari worker, service,
 * dan UI sekaligus, sedangkan `append` adalah baca-ubah-tulis yang akan menghilangkan
 * kejadian bila dua penulis membaca daftar yang sama.
 */
class SchedulerRunStore private constructor(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    /**
     * Membaca kejadian yang masih dalam retensi. Pemangkasan ikut terjadi saat baca,
     * sehingga data lama hilang tanpa perlu tugas terjadwal.
     */
    fun getEvents(nowMillis: Long = System.currentTimeMillis()): List<SchedulerRunEvent> {
        synchronized(lock) {
            return readLocked(nowMillis)
        }
    }

    fun append(event: SchedulerRunEvent, nowMillis: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val updated = readLocked(nowMillis) + event
            prefs.edit().putString(KEY_RUNS, gson.toJson(updated)).apply()
        }
    }

    fun clear() {
        synchronized(lock) {
            prefs.edit().remove(KEY_RUNS).apply()
        }
    }

    private fun readLocked(nowMillis: Long): List<SchedulerRunEvent> {
        val raw = prefs.getString(KEY_RUNS, null) ?: return emptyList()
        return SchedulerRunTimeline.retainRecent(parse(raw), nowMillis)
            .sortedBy { it.timestampMillis }
    }

    private fun parse(raw: String): List<SchedulerRunEvent> = try {
        gson.fromJson(raw, Array<StoredEvent>::class.java)
            ?.mapNotNull { it.toEvent() }
            .orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Bentuk antara saat membaca. Enum tak dikenal dari versi aplikasi yang lebih baru
     * menjadi null di sini, bukan merusak data yang bisa dibaca.
     */
    private data class StoredEvent(
        val timestampMillis: Long = 0L,
        val concern: SchedulerConcern? = null,
        val outcome: SchedulerRunOutcome? = null,
        val triggerSource: String? = null
    ) {
        fun toEvent(): SchedulerRunEvent? {
            val parsedConcern = concern ?: return null
            val parsedOutcome = outcome ?: return null
            return SchedulerRunEvent(timestampMillis, parsedConcern, parsedOutcome, triggerSource)
        }
    }

    companion object {
        const val PREFS_NAME = "maganghub_scheduler_runs"
        private const val KEY_RUNS = "runs"
        private val lock = Any()

        @Volatile
        private var shared: SchedulerRunStore? = null

        fun get(context: Context): SchedulerRunStore =
            shared ?: synchronized(lock) {
                shared ?: SchedulerRunStore(context.applicationContext).also { shared = it }
            }
    }
}

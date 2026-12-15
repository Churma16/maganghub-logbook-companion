package id.churma.maganghubcompanion.data.storage

import android.content.Context
import com.google.gson.Gson
import id.churma.maganghubcompanion.data.model.SchedulerRunEvent
import id.churma.maganghubcompanion.data.model.SchedulerRunTimeline

/**
 * Penyimpanan ledger putaran scheduler. Berkas preferensi terpisah dari log aktivitas
 * karena retensi dan bentuk datanya berbeda.
 */
class SchedulerRunStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    /**
     * Membaca kejadian yang masih dalam retensi. Pemangkasan ikut terjadi saat baca,
     * sehingga data lama hilang tanpa perlu tugas terjadwal.
     */
    fun getEvents(nowMillis: Long = System.currentTimeMillis()): List<SchedulerRunEvent> {
        val raw = prefs.getString(KEY_RUNS, null) ?: return emptyList()
        val parsed = try {
            gson.fromJson(raw, Array<SchedulerRunEvent>::class.java)?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        return SchedulerRunTimeline.retainRecent(parsed, nowMillis).sortedBy { it.timestampMillis }
    }

    fun append(event: SchedulerRunEvent, nowMillis: Long = System.currentTimeMillis()) {
        val updated = getEvents(nowMillis) + event
        prefs.edit().putString(KEY_RUNS, gson.toJson(updated)).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_RUNS).apply()
    }

    companion object {
        const val PREFS_NAME = "maganghub_scheduler_runs"
        private const val KEY_RUNS = "runs"
    }
}

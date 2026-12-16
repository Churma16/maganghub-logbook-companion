package id.churma.maganghubcompanion.util

import id.churma.maganghubcompanion.MagangHubApp
import id.churma.maganghubcompanion.data.api.ForbiddenException
import id.churma.maganghubcompanion.data.api.KemnakerAuthException
import id.churma.maganghubcompanion.data.api.RateLimitedException
import id.churma.maganghubcompanion.data.api.UnauthorizedSessionException
import id.churma.maganghubcompanion.data.model.SchedulerConcern
import id.churma.maganghubcompanion.data.model.SchedulerRunEvent
import id.churma.maganghubcompanion.data.model.SchedulerRunOutcome
import id.churma.maganghubcompanion.data.storage.SchedulerRunStore

/**
 * Pencatat putaran scheduler. Tidak pernah melempar exception agar kegagalan mencatat
 * tidak pernah menggagalkan pengecekan yang sedang berjalan.
 */
object SchedulerRunRecorder {

    /**
     * Sumber yang dihitung sebagai putaran scheduler. Aksi pengguna (buka aplikasi, widget,
     * login, tombol manual, tombol aksi di notifikasi) sudah tercatat di log aktivitas dan
     * sengaja tidak masuk jalur ini supaya baris tidak mencampur "cron jalan" dengan
     * "pengguna menekan tombol". Daftar ini mencerminkan `AttendanceCheckWorker.isAutomaticTrigger`.
     */
    private val SCHEDULER_TRIGGERS = setOf(
        "alarm",
        "periodic",
        "mentor_periodic",
        "always_on",
        "auto"
    )

    private val store: SchedulerRunStore? by lazy {
        try {
            SchedulerRunStore.get(MagangHubApp.instance)
        } catch (_: Throwable) {
            null
        }
    }

    fun isSchedulerTrigger(triggerSource: String?): Boolean =
        triggerSource == null || triggerSource in SCHEDULER_TRIGGERS

    fun record(
        concern: SchedulerConcern,
        outcome: SchedulerRunOutcome,
        triggerSource: String? = null,
        timestampMillis: Long = System.currentTimeMillis()
    ) {
        if (!isSchedulerTrigger(triggerSource)) return
        try {
            store?.append(SchedulerRunEvent(timestampMillis, concern, outcome, triggerSource))
        } catch (_: Throwable) {
            // Mencatat kegagalan tidak boleh menghentikan putaran.
        }
    }

    fun recordFailure(
        concern: SchedulerConcern,
        error: Throwable,
        triggerSource: String? = null
    ) {
        record(concern, outcomeForFailure(error), triggerSource)
    }

    fun outcomeForFailure(error: Throwable): SchedulerRunOutcome = when (error) {
        is UnauthorizedSessionException, is KemnakerAuthException -> SchedulerRunOutcome.FAILED_AUTH
        is RateLimitedException, is ForbiddenException -> SchedulerRunOutcome.FAILED_COOLDOWN
        else -> SchedulerRunOutcome.FAILED_NETWORK
    }
}

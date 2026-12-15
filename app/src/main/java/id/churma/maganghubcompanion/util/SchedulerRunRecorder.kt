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

    private val store: SchedulerRunStore? by lazy {
        try {
            SchedulerRunStore(MagangHubApp.instance)
        } catch (_: Throwable) {
            null
        }
    }

    fun record(
        concern: SchedulerConcern,
        outcome: SchedulerRunOutcome,
        triggerSource: String? = null,
        timestampMillis: Long = System.currentTimeMillis()
    ) {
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

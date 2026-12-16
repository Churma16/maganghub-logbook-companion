package id.churma.maganghubcompanion.data.repository

import android.util.Log
import id.churma.maganghubcompanion.BuildConfig
import id.churma.maganghubcompanion.data.api.AttendanceItem
import id.churma.maganghubcompanion.data.api.FeedbackApiClient
import id.churma.maganghubcompanion.data.api.FeedbackApiClientImpl
import id.churma.maganghubcompanion.data.api.ForbiddenException
import id.churma.maganghubcompanion.data.api.KemnakerAuthException
import id.churma.maganghubcompanion.data.api.MagangHubApiClient
import id.churma.maganghubcompanion.data.api.RateLimitedException
import id.churma.maganghubcompanion.data.api.UnauthorizedSessionException
import id.churma.maganghubcompanion.data.api.UpdateApiClient
import id.churma.maganghubcompanion.data.api.UpdateApiClientImpl
import id.churma.maganghubcompanion.data.model.ActivityLogCategory
import id.churma.maganghubcompanion.data.model.ActivityLogEntry
import id.churma.maganghubcompanion.data.model.ActivityLogFormatter
import id.churma.maganghubcompanion.data.model.ActivityLogLevel
import id.churma.maganghubcompanion.data.model.AttendanceCheckResult
import id.churma.maganghubcompanion.data.model.AttendanceHomeData
import id.churma.maganghubcompanion.data.model.AttendanceStatus
import id.churma.maganghubcompanion.util.ActivityLogRecorder
import id.churma.maganghubcompanion.data.model.FeedbackRequest
import id.churma.maganghubcompanion.data.model.FeedbackResponse
import id.churma.maganghubcompanion.data.model.MentorSyncResult
import id.churma.maganghubcompanion.data.model.ReminderSettings
import id.churma.maganghubcompanion.data.model.SchedulerConcern
import id.churma.maganghubcompanion.data.model.SchedulerRunOutcome
import id.churma.maganghubcompanion.data.model.ThemeMode
import id.churma.maganghubcompanion.data.model.UpdateCheckState
import id.churma.maganghubcompanion.data.model.UserProfileData
import id.churma.maganghubcompanion.data.model.UserSession
import id.churma.maganghubcompanion.data.storage.EncryptedPreferences
import id.churma.maganghubcompanion.util.VersionComparator
import id.churma.maganghubcompanion.util.SchedulerRunRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private data class AttendanceFetchTier(
    val name: String,
    val participantId: String?,
    val startDate: String?,
    val endDate: String?,
    val limit: Int
)

/**
 * Concrete implementation of AttendanceRepository managing network sync,
 * secure credential storage, and automatic session recovery.
 */
class AttendanceRepositoryImpl(
    private val apiClient: MagangHubApiClient,
    private val storage: EncryptedPreferences,
    private val feedbackApiClient: FeedbackApiClient = FeedbackApiClientImpl(),
    private val updateApiClient: UpdateApiClient = UpdateApiClientImpl(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AttendanceRepository {

    companion object {
        private const val TAG = "AttendanceRepo"
        const val MENTOR_CHECK_TTL_MILLIS = 3 * 60 * 60 * 1000L // 3 hours

        /**
         * Resolves the mentor review check TTL from user settings (minimum 1 hour).
         */
        fun mentorTtlMillis(settings: ReminderSettings): Long =
            settings.mentorRepeatIntervalMinutes.coerceAtLeast(60) * 60_000L

        /**
         * Maps an internal trigger source identifier into a concise Indonesian label
         * shown in the local activity audit log subtitle.
         */
        fun formatTriggerLabel(triggerSource: String?): String? = when (triggerSource) {
            "alarm" -> "Alarm pengingat"
            "periodic" -> "Cek berkala (30m)"
            "mentor_periodic" -> "Jadwal cek mentor"
            "always_on" -> "Widget tetap aktif (15m)"
            "notification" -> "Aksi notifikasi"
            "app_launch" -> "Buka aplikasi"
            "widget" -> "Widget"
            "manual" -> "Manual"
            "login" -> "Login"
            else -> null
        }

        /**
         * Pure function to determine whether mentor review fetch should be executed.
         * Throttled to at most once per 3 hours to conserve battery and API bandwidth.
         */
        fun isMentorCheckDue(
            currentTimeMillis: Long,
            lastCheckMillis: Long,
            ttlMillis: Long = MENTOR_CHECK_TTL_MILLIS
        ): Boolean {
            if (lastCheckMillis <= 0L) return true
            val elapsed = currentTimeMillis - lastCheckMillis
            if (elapsed < 0L) return true // Clock drifted or reset
            return elapsed >= ttlMillis
        }

        /**
         * Resolves effective end date for fetching attendances:
         * Uses earlier of todayDate or internshipEndDate (matching Nuxt frontend logic: min(today, end_date)).
         */
        fun resolveEffectiveEndDate(
            todayDate: String?,
            internshipEndDate: String?
        ): String? {
            val cleanToday = todayDate?.trim()?.take(10)?.takeIf { it.isNotBlank() }
            val cleanEnd = internshipEndDate?.trim()?.take(10)?.takeIf { it.isNotBlank() }
            return when {
                cleanToday != null && cleanEnd != null -> minOf(cleanToday, cleanEnd)
                cleanToday != null -> cleanToday
                else -> cleanEnd
            }
        }

        fun isRecoverableWithFallback(e: Exception): Boolean {
            if (e is CancellationException || e is UnauthorizedSessionException || e is RateLimitedException || e is ForbiddenException) return false
            if (e is java.net.SocketTimeoutException || e is java.net.UnknownHostException || e is java.net.ConnectException) {
                return false
            }
            return true
        }

        private fun sanitizeErrorMessage(sanitizedErr: String, defaultMessage: String): String = when (sanitizedErr) {
            "timeout" -> "Waktu habis, silakan coba lagi"
            "offline" -> "Tidak ada koneksi internet"
            "http=429" -> "Terlalu banyak permintaan (429)"
            "http=403" -> "Akses ditahan sementara (403)"
            "http=401" -> "Sesi kedaluwarsa (401)"
            else -> defaultMessage
        }

        private val USER_INITIATED_SOURCES = setOf("manual", "widget", "app_launch", "notification", "login")

        private fun isUserInitiatedSource(sourceCode: String): Boolean =
            sourceCode in USER_INITIATED_SOURCES

        fun maskUsername(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "***"
            return if (trimmed.length <= 4) {
                "***"
            } else {
                "***" + trimmed.takeLast(4)
            }
        }
    }

    private val authMutex = Mutex()

    private val _sessionFlow = MutableStateFlow(storage.getUserSession())
    override val sessionFlow: StateFlow<UserSession> = _sessionFlow.asStateFlow()

    private val _reminderSettingsFlow = MutableStateFlow(storage.getReminderSettings())
    override val reminderSettingsFlow: StateFlow<ReminderSettings> = _reminderSettingsFlow.asStateFlow()

    private val _themeModeFlow = MutableStateFlow(storage.getThemeMode())
    override val themeModeFlow: StateFlow<ThemeMode> = _themeModeFlow.asStateFlow()

    override val activityLogsFlow: StateFlow<List<ActivityLogEntry>> = storage.activityLogsFlow

    override fun getActivityLogs(): List<ActivityLogEntry> = storage.getActivityLogs()

    override fun clearActivityLogs() = storage.clearActivityLogs()

    override suspend fun login(username: String, password: String): Result<String> =
        withContext(ioDispatcher) {
            authMutex.withLock {
                performLoginLocked(username, password)
            }
        }

    private suspend fun performLoginLocked(username: String, password: String): Result<String> {
        return try {
            val token = apiClient.loginWithCredentials(username, password)
            storage.saveCredentials(username, password)
            storage.saveAccessToken(token)
            storage.resetLoginFailureCount()
            storage.resetSsoCooldown()
            try {
                val profile = apiClient.fetchUserProfile(token)
                storage.saveUserProfile(
                    fullName = profile.name,
                    photoUrl = profile.photoUrl,
                    participantId = profile.id.takeIf { it.isNotBlank() },
                    internshipStartDate = profile.internshipStartDate?.takeIf { it.isNotBlank() },
                    internshipEndDate = profile.internshipEndDate?.takeIf { it.isNotBlank() }
                )
            } catch (pe: Exception) {
                Log.w(TAG, "Best-effort profile fetch after login failed: ${pe.message}")
            }
            _sessionFlow.value = storage.getUserSession()
            Log.i(TAG, "Successfully authenticated user ${maskUsername(username)} with Kemnaker SSO")
            Result.success(token)
        } catch (e: Exception) {
            if (e is id.churma.maganghubcompanion.data.api.KemnakerAuthException) {
                storage.incrementLoginFailureCount()
            } else if (e is ForbiddenException || e is RateLimitedException) {
                val retrySec = (e as? RateLimitedException)?.retryAfterSeconds
                val until = storage.recordSsoTransientBlock(retryAfterSeconds = retrySec)
                Log.w(TAG, "SSO transient block (${e.javaClass.simpleName}); cooling down until $until")
            }
            Log.e(TAG, "Login failed for user ${maskUsername(username)} (failure count: ${storage.getLoginFailureCount()})", e)
            Result.failure(e)
        }
    }

    private fun guardAutoLoginAllowedLocked(sourceCode: String) {
        if (storage.isLoginCircuitOpen()) {
            Log.w(TAG, "SSO auto-login circuit breaker is open. Halting auto-login.")
            throw UnauthorizedSessionException("Auto-login ditangguhkan sementara demi keamanan akun Kemnaker. Silakan login manual di aplikasi.")
        }
        if (!isUserInitiatedSource(sourceCode) && storage.isSsoInCooldown()) {
            val remainingSec = ((storage.getSsoCooldownUntil() - System.currentTimeMillis()) / 1000L).coerceAtLeast(60L)
            Log.w(TAG, "SSO auto-login in cooldown ($remainingSec s remaining, source=$sourceCode).")
            throw RateLimitedException(
                retryAfterSeconds = remainingSec,
                message = "Auto-login SSO sedang jeda ($remainingSec dtk) demi menghindari blokir."
            )
        }
    }

    private suspend fun <T> executeWithValidToken(
        sourceCode: String,
        block: suspend (token: String) -> T
    ): T {
        var currentToken = storage.getAccessToken()

        // If no token exists, attempt auto-login with stored credentials (double-checked under authMutex)
        if (currentToken.isNullOrBlank()) {
            currentToken = try {
                authMutex.withLock {
                    val latestToken = storage.getAccessToken()
                    if (!latestToken.isNullOrBlank()) {
                        latestToken
                    } else {
                        val savedUsername = storage.getUsername()
                        val savedPassword = storage.getPassword()
                        if (savedUsername.isNullOrBlank() || savedPassword.isNullOrBlank()) {
                            throw UnauthorizedSessionException("Belum login. Masukkan kredensial Kemnaker terlebih dahulu.")
                        }

                        guardAutoLoginAllowedLocked(sourceCode)

                        Log.i(TAG, "No active token found; attempting auto-login with stored credentials")
                        val loginResult = performLoginLocked(savedUsername, savedPassword)
                        if (loginResult.isFailure) {
                            throw (loginResult.exceptionOrNull() ?: UnauthorizedSessionException("Auto-login failed"))
                        }
                        SchedulerRunRecorder.record(
                            SchedulerConcern.SESI,
                            SchedulerRunOutcome.REFRESHED,
                            sourceCode
                        )
                        storage.getAccessToken()
                    }
                }
            } catch (authFailure: Exception) {
                if (authFailure is CancellationException) throw authFailure
                SchedulerRunRecorder.recordFailure(SchedulerConcern.SESI, authFailure, sourceCode)
                throw authFailure
            }
        }

        return try {
            block(currentToken.orEmpty())
        } catch (e: UnauthorizedSessionException) {
            val failedToken = currentToken.orEmpty()
            val refreshedToken = try {
                authMutex.withLock {
                    val latestToken = storage.getAccessToken()
                    if (!latestToken.isNullOrBlank() && latestToken != failedToken) {
                        Log.i(TAG, "Token already refreshed by concurrent request; reusing updated token (source=$sourceCode).")
                        latestToken
                    } else {
                        // Token expired: attempt automatic re-login if credentials exist
                        val savedUsername = storage.getUsername()
                        val savedPassword = storage.getPassword()
                        if (savedUsername.isNullOrBlank() || savedPassword.isNullOrBlank()) {
                            throw e
                        }

                        guardAutoLoginAllowedLocked(sourceCode)

                        Log.w(TAG, "Access token expired (401). Attempting re-authentication with Kemnaker SSO...")
                        val reloginResult = performLoginLocked(savedUsername, savedPassword)
                        if (reloginResult.isFailure) {
                            throw reloginResult.exceptionOrNull() ?: e
                        }

                        ActivityLogRecorder.record(
                            storage = storage,
                            category = ActivityLogCategory.STATUS_CHECK,
                            level = ActivityLogLevel.INFO,
                            title = "Sesi SSO diperbarui",
                            subtitle = "Login ulang otomatis berhasil",
                            eventCode = "sso.refresh",
                            rawDetails = "source=$sourceCode result=ok"
                        )
                        SchedulerRunRecorder.record(
                            SchedulerConcern.SESI,
                            SchedulerRunOutcome.REFRESHED,
                            sourceCode
                        )

                        storage.getAccessToken().orEmpty()
                    }
                }
            } catch (refreshFailure: Exception) {
                if (refreshFailure is CancellationException) throw refreshFailure
                SchedulerRunRecorder.recordFailure(SchedulerConcern.SESI, refreshFailure, sourceCode)
                throw refreshFailure
            }

            try {
                block(refreshedToken)
            } catch (retryFailure: Exception) {
                if (retryFailure is CancellationException) throw retryFailure
                // Kegagalan jaringan biasa bukan masalah sesi, dan percobaan pertama pun tidak
                // dicatat. Hanya kegagalan yang benar-benar menyangkut sesi yang masuk baris SESI.
                val sessionOutcome = SchedulerRunRecorder.outcomeForFailure(retryFailure)
                val isSessionFailure = retryFailure is UnauthorizedSessionException ||
                    retryFailure is KemnakerAuthException ||
                    retryFailure is RateLimitedException ||
                    retryFailure is ForbiddenException
                if (isSessionFailure) {
                    SchedulerRunRecorder.record(SchedulerConcern.SESI, sessionOutcome, sourceCode)
                }
                throw retryFailure
            }
        }
    }

    private suspend fun fetchAndSavePendingMentorReviews(
        validToken: String,
        now: Long,
        todayDate: String?,
        participantId: String?,
        startDate: String?,
        endDate: String?,
        throwOnError: Boolean = false
    ): MentorSyncResult {
        var pendingCount = storage.getPendingMentorReviewCount()
        var approvedCount = 0
        var debugMsg = storage.getLastMentorSyncDebug()

        if (validToken.isBlank()) {
            return MentorSyncResult(pendingCount, approvedCount, debugMsg, fetchFailed = true)
        }

        val effectiveEndDate = resolveEffectiveEndDate(
            todayDate = todayDate,
            internshipEndDate = endDate
        )
        val tiers = listOf(
            AttendanceFetchTier("full_500", participantId, startDate?.take(10), effectiveEndDate, 500),
            AttendanceFetchTier("full_100", participantId, startDate?.take(10), effectiveEndDate, 100),
            AttendanceFetchTier("pid_only", participantId, null, null, 100),
            AttendanceFetchTier("bare", null, null, null, 100)
        )
        var attendances = emptyList<AttendanceItem>()
        var fetchError: String? = null
        var lastException: Exception? = null

        for ((index, tier) in tiers.withIndex()) {
            try {
                attendances = apiClient.fetchAttendances(
                    monevAccessToken = validToken,
                    participantId = tier.participantId,
                    startDate = tier.startDate,
                    endDate = tier.endDate,
                    limit = tier.limit
                )
                fetchError = null
                lastException = null
                break
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is UnauthorizedSessionException) throw e
                if (e is RateLimitedException) throw e
                if (e is ForbiddenException) throw e
                fetchError = e.message ?: e.javaClass.simpleName
                lastException = e
                if (!isRecoverableWithFallback(e) || index == tiers.lastIndex) {
                    Log.w(TAG, "fetchAttendances aborted on tier ${tier.name}: $fetchError")
                    break
                }
                Log.w(TAG, "fetchAttendances tier ${tier.name} failed ($fetchError), attempting next tier...")
            }
        }

        val pIdMask = if (!participantId.isNullOrBlank()) "${participantId.take(8)}.." else "null"
        if (fetchError == null) {
            val previousPending = storage.getPendingMentorReviewCount()
            pendingCount = apiClient.calculatePendingMentorReviewCount(attendances)
            if (previousPending > 0 && pendingCount < previousPending) {
                approvedCount = previousPending - pendingCount
                Log.i(TAG, "Detected mentor approval: previous=$previousPending, current=$pendingCount, approved=$approvedCount")
            }
            storage.savePendingMentorReviewCount(pendingCount)
            storage.saveLastMentorCheckTimestamp(now)
            debugMsg = "pId=$pIdMask, ${startDate?.take(10)}..$effectiveEndDate, fetched=${attendances.size}, pending=$pendingCount"
            storage.saveLastMentorSyncDebug(debugMsg)
            Log.i(TAG, "Refreshed pending mentor review count: $pendingCount ($debugMsg)")
        } else {
            debugMsg = "pId=$pIdMask, err=$fetchError"
            storage.saveLastMentorSyncDebug(debugMsg)
            if (throwOnError) {
                throw (lastException ?: IllegalStateException(fetchError))
            }
        }

        return MentorSyncResult(pendingCount, approvedCount, debugMsg, fetchFailed = fetchError != null)
    }

    override suspend fun checkAttendance(
        forceRefresh: Boolean,
        triggerSource: String?
    ): Result<AttendanceCheckResult> =
        withContext(ioDispatcher) {
            val sourceLabel = triggerSource ?: if (forceRefresh) "manual" else "auto"
            try {
                val homeData = executeWithValidToken(sourceLabel) { token ->
                    apiClient.fetchTodayAttendanceStatus(token)
                }
                SchedulerRunRecorder.record(
                    SchedulerConcern.SESI,
                    SchedulerRunOutcome.RAN,
                    sourceLabel
                )

                val status = homeData.toAttendanceStatus()
                val now = System.currentTimeMillis()
                storage.saveAttendanceCache(homeData, status, now)

                var participantId = storage.getParticipantId()
                var startDate = storage.getInternshipStartDate()
                var endDate = storage.getInternshipEndDate()

                if (forceRefresh || participantId.isNullOrBlank() || startDate.isNullOrBlank() || endDate.isNullOrBlank() || storage.getFullName().isNullOrBlank()) {
                    try {
                        val validToken = storage.getAccessToken().orEmpty()
                        if (validToken.isNotBlank()) {
                            val profile = apiClient.fetchUserProfile(validToken)
                            storage.saveUserProfile(
                                fullName = profile.name,
                                photoUrl = profile.photoUrl,
                                participantId = profile.id.takeIf { it.isNotBlank() },
                                internshipStartDate = profile.internshipStartDate?.takeIf { it.isNotBlank() },
                                internshipEndDate = profile.internshipEndDate?.takeIf { it.isNotBlank() }
                            )
                            if (profile.id.isNotBlank()) participantId = profile.id
                            if (!profile.internshipStartDate.isNullOrBlank()) startDate = profile.internshipStartDate
                            if (!profile.internshipEndDate.isNullOrBlank()) endDate = profile.internshipEndDate
                            Log.i(TAG, "Profile refreshed: pId=$participantId, start=$startDate, end=$endDate")
                        }
                    } catch (pe: Exception) {
                        Log.w(TAG, "Best-effort profile fetch during check failed: ${pe.message}")
                    }
                }

                // Best-effort fetch attendances to calculate and cache pending mentor review count.
                // Throttled to user's mentorRepeatIntervalMinutes (min 1h) to conserve battery and API bandwidth,
                // but respects forceRefresh = true for explicit manual user refreshes.
                var pendingCount = storage.getPendingMentorReviewCount()
                var approvedCount = 0
                val lastMentorCheck = storage.getLastMentorCheckTimestamp()
                val mentorTtl = mentorTtlMillis(storage.getReminderSettings())
                val isDue = isMentorCheckDue(
                    currentTimeMillis = now,
                    lastCheckMillis = lastMentorCheck,
                    ttlMillis = mentorTtl
                )

                var debugMsg = storage.getLastMentorSyncDebug()
                if (forceRefresh || isDue) {
                    try {
                        val mentorSync = fetchAndSavePendingMentorReviews(
                            validToken = storage.getAccessToken().orEmpty(),
                            now = now,
                            todayDate = homeData.date,
                            participantId = participantId,
                            startDate = startDate,
                            endDate = endDate
                        )
                        pendingCount = mentorSync.pendingCount
                        approvedCount = mentorSync.approvedCount
                        debugMsg = mentorSync.debugMsg
                        SchedulerRunRecorder.record(
                            SchedulerConcern.PENDING_MENTOR,
                            if (mentorSync.fetchFailed) {
                                SchedulerRunOutcome.FAILED_NETWORK
                            } else {
                                SchedulerRunOutcome.RAN
                            },
                            sourceLabel
                        )
                    } catch (ae: Exception) {
                        if (ae is CancellationException) throw ae
                        if (ae is UnauthorizedSessionException) throw ae
                        Log.w(TAG, "Best-effort attendances fetch for mentor review count failed: ${ae.message}")
                        SchedulerRunRecorder.recordFailure(
                            SchedulerConcern.PENDING_MENTOR,
                            ae,
                            sourceLabel
                        )
                    }
                } else {
                    Log.d(TAG, "Skipping mentor review fetch (throttled, last check: ${(now - lastMentorCheck) / 60000} mins ago)")
                    SchedulerRunRecorder.record(
                        SchedulerConcern.PENDING_MENTOR,
                        SchedulerRunOutcome.SKIPPED_NOT_DUE,
                        sourceLabel
                    )
                }

                _sessionFlow.value = storage.getUserSession()

                val result = AttendanceCheckResult(
                    status = status,
                    data = homeData,
                    checkedAt = now,
                    isSuccess = true,
                    pendingMentorReviewCount = pendingCount,
                    approvedMentorReviewCount = approvedCount,
                    mentorSyncDebug = debugMsg
                )
                val triggerLabel = formatTriggerLabel(triggerSource)
                val (statusText, rawResult) = when (status) {
                    AttendanceStatus.HADIR -> "Sudah lengkap" to "complete"
                    AttendanceStatus.BELUM_HADIR -> "Belum lengkap" to "incomplete"
                    AttendanceStatus.LIBUR -> "Hari libur" to "holiday"
                    AttendanceStatus.TIDAK_AKTIF -> "Magang tidak aktif" to "inactive"
                    AttendanceStatus.UNKNOWN -> "Status tidak diketahui" to "unknown"
                }
                val checkSubtitle = if (triggerLabel != null) "$statusText • $triggerLabel" else statusText
                ActivityLogRecorder.record(
                    storage = storage,
                    category = ActivityLogCategory.STATUS_CHECK,
                    level = ActivityLogLevel.INFO,
                    title = if (forceRefresh) "Cek status manual" else "Cek status otomatis",
                    subtitle = checkSubtitle,
                    eventCode = "status.check",
                    rawDetails = "source=$sourceLabel result=$rawResult",
                    timestampMillis = now
                )
                Result.success(result)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Attendance check failed", e)
                val sanitizedErr = ActivityLogFormatter.sanitizeErrorDetail(e)
                val triggerLabel = formatTriggerLabel(triggerSource)
                val errorBase = sanitizeErrorMessage(sanitizedErr, "Gagal mengambil data kehadiran")
                ActivityLogRecorder.record(
                    storage = storage,
                    category = ActivityLogCategory.ERROR,
                    level = ActivityLogLevel.ERROR,
                    title = "Gagal terhubung ke Monev",
                    subtitle = if (triggerLabel != null) "$errorBase • $triggerLabel" else errorBase,
                    eventCode = "monev.request",
                    rawDetails = "source=$sourceLabel err=$sanitizedErr"
                )
                val cachedStatus = storage.getLastAttendanceStatus()
                val cachedData = storage.getLastHomeData()
                val cachedTime = storage.getLastCheckTimestamp()
                val cachedPendingCount = storage.getPendingMentorReviewCount()
                val cachedDebug = storage.getLastMentorSyncDebug()

                val fallbackResult = AttendanceCheckResult(
                    status = cachedStatus,
                    data = cachedData,
                    checkedAt = if (cachedTime > 0) cachedTime else System.currentTimeMillis(),
                    isSuccess = false,
                    errorMessage = e.message ?: "Gagal mengambil data kehadiran",
                    pendingMentorReviewCount = cachedPendingCount,
                    mentorSyncDebug = cachedDebug
                )
                Result.failure(e)
            }
        }

    override suspend fun syncPendingMentorReviews(
        triggerSource: String?
    ): Result<MentorSyncResult> = withContext(ioDispatcher) {
        val sourceLabel = triggerSource ?: "auto"
        try {
            val cachedHome = storage.getLastHomeData()
            val mentorSync = executeWithValidToken(sourceLabel) { token ->
                fetchAndSavePendingMentorReviews(
                    validToken = token,
                    now = System.currentTimeMillis(),
                    todayDate = cachedHome?.date,
                    participantId = storage.getParticipantId(),
                    startDate = storage.getInternshipStartDate(),
                    endDate = storage.getInternshipEndDate(),
                    throwOnError = true
                )
            }
            val now = System.currentTimeMillis()
            _sessionFlow.value = storage.getUserSession()
            SchedulerRunRecorder.record(
                SchedulerConcern.SESI,
                SchedulerRunOutcome.RAN,
                sourceLabel
            )
            SchedulerRunRecorder.record(
                SchedulerConcern.PENDING_MENTOR,
                SchedulerRunOutcome.RAN,
                sourceLabel
            )

            val triggerLabel = formatTriggerLabel(triggerSource)
            val summaryText = buildString {
                append("${mentorSync.pendingCount} menunggu")
                if (mentorSync.approvedCount > 0) {
                    append(", ${mentorSync.approvedCount} disetujui")
                }
                if (triggerLabel != null) {
                    append(" • $triggerLabel")
                }
            }
            ActivityLogRecorder.record(
                storage = storage,
                category = ActivityLogCategory.STATUS_CHECK,
                level = ActivityLogLevel.INFO,
                title = "Cek logbook pending",
                subtitle = summaryText,
                eventCode = "mentor.check",
                rawDetails = "source=$sourceLabel pending=${mentorSync.pendingCount} approved=${mentorSync.approvedCount}",
                timestampMillis = now
            )
            Result.success(mentorSync)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Pending mentor review sync failed", e)
            SchedulerRunRecorder.recordFailure(SchedulerConcern.PENDING_MENTOR, e, sourceLabel)
            val sanitizedErr = ActivityLogFormatter.sanitizeErrorDetail(e)
            val triggerLabel = formatTriggerLabel(triggerSource)
            val errorBase = sanitizeErrorMessage(sanitizedErr, "Gagal memeriksa logbook pending")
            ActivityLogRecorder.record(
                storage = storage,
                category = ActivityLogCategory.ERROR,
                level = ActivityLogLevel.ERROR,
                title = "Gagal cek logbook pending",
                subtitle = if (triggerLabel != null) "$errorBase • $triggerLabel" else errorBase,
                eventCode = "mentor.request",
                rawDetails = "source=$sourceLabel err=$sanitizedErr"
            )
            Result.failure(e)
        }
    }

    override suspend fun logout() {
        withContext(ioDispatcher) {
            storage.clearAll()
            _sessionFlow.value = storage.getUserSession()
            Log.i(TAG, "Logged out and cleared all session data")
        }
    }

    override suspend fun updateReminderSettings(settings: ReminderSettings) {
        withContext(ioDispatcher) {
            storage.saveReminderSettings(settings)
            _reminderSettingsFlow.value = settings
        }
    }

    override suspend fun setThemeMode(themeMode: ThemeMode) {
        withContext(ioDispatcher) {
            storage.saveThemeMode(themeMode)
            _themeModeFlow.value = themeMode
        }
    }

    override suspend fun refreshUserProfile(): Result<UserProfileData> =
        withContext(ioDispatcher) {
            try {
                val token = storage.getAccessToken()
                if (token.isNullOrBlank()) {
                    return@withContext Result.failure(UnauthorizedSessionException("Belum login"))
                }
                val profile = apiClient.fetchUserProfile(token)
                storage.saveUserProfile(
                    fullName = profile.name,
                    photoUrl = profile.photoUrl,
                    participantId = profile.id.takeIf { it.isNotBlank() },
                    internshipStartDate = profile.internshipStartDate?.takeIf { it.isNotBlank() },
                    internshipEndDate = profile.internshipEndDate?.takeIf { it.isNotBlank() }
                )
                _sessionFlow.value = storage.getUserSession()
                Result.success(profile)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to refresh user profile: ${e.message}")
                Result.failure(e)
            }
        }

    override fun getCachedHomeData(): AttendanceHomeData? = storage.getLastHomeData()

    override fun getCachedStatus(): AttendanceStatus = storage.getLastAttendanceStatus()

    override fun getLastCheckTimestamp(): Long = storage.getLastCheckTimestamp()

    override fun hasSavedCredentials(): Boolean = storage.hasCredentials()

    override suspend fun submitFeedback(request: FeedbackRequest): Result<FeedbackResponse> =
        withContext(ioDispatcher) {
            feedbackApiClient.sendFeedback(request)
        }

    override suspend fun snoozeMentorReminderOneDay() {
        withContext(ioDispatcher) {
            val snoozeUntil = System.currentTimeMillis() + 24 * 60 * 60 * 1000L
            storage.saveMentorSnoozedUntil(snoozeUntil)
            val updatedSettings = storage.getReminderSettings().copy(mentorSnoozedUntil = snoozeUntil)
            storage.saveReminderSettings(updatedSettings)
            _reminderSettingsFlow.value = updatedSettings
            Log.i(TAG, "Snoozed mentor review reminder until $snoozeUntil")
        }
    }

    override fun getCachedPendingMentorReviewCount(): Int = storage.getPendingMentorReviewCount()

    override fun getLastMentorSyncDebug(): String? = storage.getLastMentorSyncDebug()

    override suspend fun checkForUpdates(): Result<UpdateCheckState> = withContext(ioDispatcher) {
        val releaseResult = updateApiClient.getLatestRelease()
        releaseResult.fold(
            onSuccess = { info ->
                storage.saveLastUpdateCheckTimestamp(System.currentTimeMillis())
                if (info == null) {
                    // No newer stable release published yet -> current build is up to date
                    Result.success(UpdateCheckState.UpToDate)
                } else {
                    val updateAvailable = VersionComparator.isUpdateAvailable(BuildConfig.VERSION_NAME, info.versionName)
                    if (updateAvailable) {
                        Result.success(UpdateCheckState.Available(info))
                    } else {
                        Result.success(UpdateCheckState.UpToDate)
                    }
                }
            },
            onFailure = { e ->
                // Do not update timestamp on network/API failure so last successful check is preserved
                Result.failure(e)
            }
        )
    }

    override fun getLastUpdateCheckTimestamp(): Long = storage.getLastUpdateCheckTimestamp()
}

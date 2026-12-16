package id.churma.maganghubcompanion.ui.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import id.churma.maganghubcompanion.BuildConfig
import id.churma.maganghubcompanion.MagangHubApp
import id.churma.maganghubcompanion.background.AlwaysOnService
import id.churma.maganghubcompanion.background.AttendanceAlarmScheduler
import id.churma.maganghubcompanion.background.NotificationHelper
import id.churma.maganghubcompanion.data.model.AttendanceCheckResult
import id.churma.maganghubcompanion.data.model.AttendanceStatus
import id.churma.maganghubcompanion.data.model.FeedbackRequest
import id.churma.maganghubcompanion.data.model.FeedbackType
import id.churma.maganghubcompanion.data.model.LegalDocumentType
import id.churma.maganghubcompanion.data.model.ReminderSettings
import id.churma.maganghubcompanion.data.model.SchedulerRunEvent
import id.churma.maganghubcompanion.data.model.ThemeMode
import id.churma.maganghubcompanion.data.model.UpdateCheckState
import id.churma.maganghubcompanion.data.repository.AttendanceRepository
import id.churma.maganghubcompanion.data.repository.AttendanceRepositoryImpl
import id.churma.maganghubcompanion.data.storage.SchedulerRunStore
import id.churma.maganghubcompanion.widget.AttendanceWidgetHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class AttendanceViewModel(
    private val repository: AttendanceRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AttendanceUiState(
            isLoggedIn = repository.hasSavedCredentials(),
            fullName = repository.sessionFlow.value.fullName,
            photoUrl = repository.sessionFlow.value.photoUrl,
            attendanceStatus = repository.getCachedStatus(),
            attendanceData = repository.getCachedHomeData(),
            pendingMentorReviewCount = repository.getCachedPendingMentorReviewCount(),
            mentorSyncDebug = repository.getLastMentorSyncDebug(),
            lastSyncTimestamp = repository.getLastCheckTimestamp(),
            reminderSettings = repository.reminderSettingsFlow.value,
            themeMode = repository.themeModeFlow.value,
            lastUpdateCheckTimestamp = repository.getLastUpdateCheckTimestamp()
        )
    )
    val uiState: StateFlow<AttendanceUiState> = _uiState.asStateFlow()

    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    fun selectTab(tab: Int) {
        _selectedTab.value = tab
    }

    private var checkAttendanceJob: Job? = null
    private var checkUpdatesJob: Job? = null

    /**
     * Handles app entry originating from the home screen widget.
     * Selects Dashboard tab and triggers an immediate on-demand attendance sync
     * so that both the in-app status and widget are refreshed to the factual state.
     */
    fun onOpenedFromWidget() {
        selectTab(0)
        if (repository.hasSavedCredentials()) {
            checkAttendanceNow(silent = false, triggerSource = "widget")
        } else {
            triggerWidgetUpdate()
        }
    }

    private val wibZoneId = ZoneId.of("Asia/Jakarta")
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
    private val fullDateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm 'WIB'", Locale("id", "ID"))

    private fun triggerWidgetUpdate() {
        try {
            AttendanceWidgetHelper.updateWidgetAsync(MagangHubApp.instance)
        } catch (_: Throwable) {
            // Safe when running unit tests without application context
        }
    }

    private fun syncAlwaysOnService() {
        try {
            AlwaysOnService.syncState(MagangHubApp.instance.applicationContext)
        } catch (_: Throwable) {
            // Safe when running unit tests without application context
        }
    }

    init {
        // Collect repository session
        viewModelScope.launch {
            repository.sessionFlow.collect { session ->
                _uiState.update { current ->
                    current.copy(
                        isLoggedIn = session.isLoggedIn,
                        username = session.username,
                        fullName = session.fullName,
                        photoUrl = session.photoUrl
                    )
                }
                updateNextReminderString()
            }
        }

        // Collect reminder settings
        viewModelScope.launch {
            repository.reminderSettingsFlow.collect { settings ->
                _uiState.update { current ->
                    current.copy(reminderSettings = settings)
                }
                updateNextReminderString()
            }
        }

        // Collect theme display mode
        viewModelScope.launch {
            repository.themeModeFlow.collect { mode ->
                _uiState.update { it.copy(themeMode = mode) }
            }
        }

        // Collect local activity audit logs
        viewModelScope.launch {
            repository.activityLogsFlow.collect { logs ->
                _uiState.update { it.copy(activityLogs = logs) }
            }
        }

        // Initial check if credentials are saved
        if (repository.hasSavedCredentials()) {
            checkAttendanceNow(silent = true, triggerSource = "app_launch")
        } else {
            updateNextReminderString()
            triggerWidgetUpdate()
        }

        checkForUpdates(silent = true)
    }

    /**
     * Triggers manual or automated attendance check.
     */
    fun checkAttendanceNow(
        silent: Boolean = false,
        triggerSource: String = if (silent) "app_launch" else "manual"
    ) {
        // If an automated silent check is already in progress, avoid duplicate concurrent network calls
        if (checkAttendanceJob?.isActive == true && silent) {
            return
        }
        checkAttendanceJob?.cancel()
        checkAttendanceJob = viewModelScope.launch {
            _uiState.update { it.copy(isChecking = true, errorMessage = null, successMessage = null) }
            triggerWidgetUpdate()

            val result = repository.checkAttendance(forceRefresh = !silent, triggerSource = triggerSource)
            result.fold(
                onSuccess = { checkResult ->
                    _uiState.update { current ->
                        val successMsg = when {
                            checkResult.approvedMentorReviewCount > 0 -> {
                                if (checkResult.pendingMentorReviewCount == 0) {
                                    if (checkResult.approvedMentorReviewCount == 1) {
                                        "Logbook kamu telah disetujui mentor! 🎉"
                                    } else {
                                        "Semua logbook (${checkResult.approvedMentorReviewCount} laporan) telah disetujui mentor! 🎉"
                                    }
                                } else {
                                    "${checkResult.approvedMentorReviewCount} logbook telah disetujui mentor! 👍"
                                }
                            }
                            !silent -> "Logbook berhasil dicek!"
                            else -> null
                        }
                        current.copy(
                            isChecking = false,
                            attendanceStatus = checkResult.status,
                            attendanceData = checkResult.data,
                            pendingMentorReviewCount = checkResult.pendingMentorReviewCount,
                            mentorSyncDebug = checkResult.mentorSyncDebug ?: repository.getLastMentorSyncDebug(),
                            lastSyncTimestamp = checkResult.checkedAt,
                            successMessage = successMsg,
                            errorMessage = null
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update { current ->
                        current.copy(
                            isChecking = false,
                            mentorSyncDebug = repository.getLastMentorSyncDebug(),
                            errorMessage = error.message ?: "Gagal memeriksa status logbook"
                        )
                    }
                }
            )
            updateNextReminderString()
            triggerWidgetUpdate()
        }
    }

    /**
     * Logs in with Kemnaker credentials and initiates immediate attendance sync.
     */
    fun login(username: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, successMessage = null) }

            val loginResult = repository.login(username, password)
            loginResult.fold(
                onSuccess = {
                    _uiState.update { current ->
                        current.copy(
                            isLoading = false,
                            isLoginDialogOpen = false,
                            successMessage = "Login berhasil tersambung ke SSO Kemnaker!"
                        )
                    }
                    // Event-driven instant widget update to drop SESI_BERAKHIR immediately
                    triggerWidgetUpdate()
                    syncAlwaysOnService()
                    // Immediately check attendance
                    checkAttendanceNow(silent = false, triggerSource = "login")
                },
                onFailure = { error ->
                    _uiState.update { current ->
                        current.copy(
                            isLoading = false,
                            errorMessage = "Login gagal: ${error.message ?: "Periksa username/password"}"
                        )
                    }
                }
            )
        }
    }

    /**
     * Clears credentials and active session.
     */
    fun logout() {
        viewModelScope.launch {
            repository.logout()
            _uiState.update {
                AttendanceUiState(
                    isLoggedIn = false,
                    username = "",
                    attendanceStatus = AttendanceStatus.UNKNOWN,
                    attendanceData = null,
                    pendingMentorReviewCount = 0,
                    lastSyncTimestamp = 0L,
                    reminderSettings = repository.reminderSettingsFlow.value,
                    successMessage = "Berhasil logout dari sistem"
                )
            }
            updateNextReminderString()
            triggerWidgetUpdate()
            syncAlwaysOnService()
        }
    }

    /**
     * Updates reminder settings in repository and persistent storage.
     */
    fun updateReminderSettings(settings: ReminderSettings) {
        viewModelScope.launch {
            repository.updateReminderSettings(settings)
            _uiState.update { it.copy(reminderSettings = settings) }
            updateNextReminderString()
            triggerWidgetUpdate()
            syncAlwaysOnService()
            try {
                AttendanceAlarmScheduler.scheduleNextAlarm(MagangHubApp.instance.applicationContext)
            } catch (_: Exception) {
                // Fallback for pure JVM unit tests where Application context is unavailable
            }
        }
    }

    /**
     * Refreshes user profile (name, photo) from Monev API.
     */
    fun refreshUserProfile() {
        viewModelScope.launch {
            repository.refreshUserProfile()
        }
    }

    /**
     * Opens or closes the login dialog.
     */
    fun setLoginDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isLoginDialogOpen = open, resumeLoginOnLegalDismiss = false, errorMessage = null) }
    }

    /**
     * Clears banner / snackbar messages.
     */
    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }

    /**
     * Sets a transient success message.
     */
    fun setSuccessMessage(message: String?) {
        _uiState.update { it.copy(successMessage = message, errorMessage = null) }
    }

    /**
     * Sets a transient error message.
     */
    fun setErrorMessage(message: String?) {
        _uiState.update { it.copy(errorMessage = message, successMessage = null) }
    }

    /**
     * Opens or closes the feedback bottom sheet.
     */
    fun setFeedbackSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isFeedbackSheetOpen = open, errorMessage = null) }
    }

    /**
     * Shows the in-app legal document bottom sheet (Privacy Policy or Terms of Service).
     * If the login dialog was currently open, it is temporarily hidden so the legal drawer
     * renders cleanly on top, and automatically resumes when the sheet is dismissed.
     */
    fun showLegalDocument(type: LegalDocumentType) {
        _uiState.update { current ->
            current.copy(
                activeLegalDocument = type,
                isLoginDialogOpen = false,
                resumeLoginOnLegalDismiss = current.resumeLoginOnLegalDismiss || current.isLoginDialogOpen
            )
        }
    }

    /**
     * Dismisses the active legal document bottom sheet.
     * If opened from the login dialog, restores the login dialog back on screen.
     */
    fun dismissLegalDocument() {
        _uiState.update { current ->
            current.copy(
                activeLegalDocument = null,
                isLoginDialogOpen = current.resumeLoginOnLegalDismiss || current.isLoginDialogOpen,
                resumeLoginOnLegalDismiss = false
            )
        }
    }

    /**
     * Submits user feedback (bug report, feature suggestion, general feedback).
     */
    fun submitFeedback(
        type: FeedbackType,
        message: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (message.isBlank()) {
            val error = "Masukan tidak boleh kosong"
            setErrorMessage(error)
            onError(error)
            return
        }

        val request = FeedbackRequest(
            type = type,
            message = message.trim(),
            appVersion = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            deviceModel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
            osVersion = "Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})",
            timestamp = System.currentTimeMillis()
        )

        viewModelScope.launch {
            _uiState.update { it.copy(isSubmittingFeedback = true) }
            val result = repository.submitFeedback(request)
            _uiState.update { it.copy(isSubmittingFeedback = false) }

            result.onSuccess {
                setFeedbackSheetOpen(false)
                setSuccessMessage("Terima kasih! Masukanmu berhasil dikirim.")
                onSuccess()
            }.onFailure { err ->
                val errorMsg = err.message ?: "Gagal mengirim masukan. Coba lagi nanti."
                setErrorMessage(errorMsg)
                onError(errorMsg)
            }
        }
    }

    val isPreviewOrDebugBuild: Boolean
        get() = try {
            BuildConfig.DEBUG || MagangHubApp.instance.packageName.endsWith(".preview")
        } catch (_: Throwable) {
            BuildConfig.DEBUG
        }

    /**
     * Toggles the preview QA test notification bottom sheet.
     */
    fun setTestNotificationSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isTestNotificationSheetOpen = open) }
    }

    /**
     * Triggers the daily reminder notification mockup ("Logbook hari ini belum diisi").
     */
    fun testDailyReminderNotification(context: Context) {
        val settings = _uiState.value.reminderSettings
        NotificationHelper.showReminderNotification(
            context = context,
            soundEnabled = settings.soundEnabled,
            vibrationEnabled = settings.vibrationEnabled,
            intervalMinutes = settings.intervalMinutes
        )
        _uiState.update { it.copy(successMessage = "Notifikasi pengingat harian dikirim!") }
    }

    /**
     * Triggers the mentor review reminder notification mockup ("Peninjauan mentor tertunda").
     */
    fun testMentorReviewNotification(context: Context) {
        val settings = _uiState.value.reminderSettings
        NotificationHelper.showMentorReviewReminderNotification(
            context = context,
            pendingCount = 5,
            thresholdDays = settings.mentorReviewThresholdDays,
            soundEnabled = settings.soundEnabled,
            vibrationEnabled = settings.vibrationEnabled
        )
        _uiState.update { it.copy(successMessage = "Notifikasi peninjauan mentor dikirim!") }
    }

    /**
     * Triggers the completion notification mockup ("Semua beres hari ini").
     */
    fun testSuccessNotification(context: Context) {
        NotificationHelper.showSuccessNotification(context)
        _uiState.update { it.copy(successMessage = "Notifikasi 'Semua beres hari ini' dikirim (auto-dismiss 12s)!") }
    }

    /**
     * Fires a local test notification to verify channel and sound configurations.
     */
    fun testNotification(context: Context) {
        val currentStatus = _uiState.value.attendanceStatus
        if (currentStatus == AttendanceStatus.HADIR) {
            NotificationHelper.showSuccessNotification(context)
        } else {
            val settings = _uiState.value.reminderSettings
            NotificationHelper.showReminderNotification(
                context = context,
                soundEnabled = settings.soundEnabled,
                vibrationEnabled = settings.vibrationEnabled,
                intervalMinutes = settings.intervalMinutes
            )
        }

        _uiState.update { it.copy(successMessage = "Notifikasi pengujian berhasil dikirim!") }
    }

    /**
     * Formats last sync timestamp to readable Indonesian string.
     */
    fun formatLastSync(timestamp: Long): String {
        if (timestamp <= 0L) return "Belum pernah disinkronkan"
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(timestamp), wibZoneId)
        return zdt.format(fullDateTimeFormatter)
    }

    internal fun updateNextReminderString(now: ZonedDateTime = ZonedDateTime.now(wibZoneId)) {
        val settings = _uiState.value.reminderSettings
        val status = _uiState.value.attendanceStatus

        val text = when {
            !settings.isEnabled -> "Pengingat dinonaktifkan di pengaturan"
            status == AttendanceStatus.HADIR -> "Tuntas hari ini (Tidak ada pengingat)"
            status == AttendanceStatus.LIBUR -> "Hari libur / non-aktif (Tidak ada pengingat)"
            status == AttendanceStatus.TIDAK_AKTIF -> "Magang tidak aktif"
            now.hour < settings.startHour -> {
                val reminderTime = now.withHour(settings.startHour).withMinute(0).withSecond(0)
                "Hari ini pukul ${reminderTime.format(timeFormatter)} WIB"
            }
            now.hour >= settings.startHour && now.hour < settings.endHour -> {
                val interval = if (settings.intervalMinutes > 0) settings.intervalMinutes else 30
                val nextTime = now.plusMinutes(interval.toLong()).withSecond(0)
                if (nextTime.toLocalDate() != now.toLocalDate() || nextTime.hour >= settings.endHour) {
                    "Batas akhir logbook 23:59 WIB"
                } else {
                    val intervalStr = if (interval >= 60) {
                        if (interval % 60 == 0) "${interval / 60} jam" else "${interval / 60} jam ${interval % 60} m"
                    } else "$interval m"
                    "Aktif pukul ${nextTime.format(timeFormatter)} WIB (setiap $intervalStr)"
                }
            }
            else -> "Batas logbook 23:59 WIB telah lewat"
        }

        _uiState.update { it.copy(nextReminderFormatted = text) }
    }

    /**
     * Updates theme mode override selection (System, Light, Dark).
     */
    fun setThemeMode(themeMode: ThemeMode) {
        viewModelScope.launch {
            repository.setThemeMode(themeMode)
            triggerWidgetUpdate()
        }
    }

    /**
     * Postpones mentor review reminders for 24 hours.
     */
    fun snoozeMentorReminderOneDay() {
        viewModelScope.launch {
            repository.snoozeMentorReminderOneDay()
            _uiState.update { it.copy(successMessage = "Pengingat mentor ditunda 1 hari") }
            triggerWidgetUpdate()
        }
    }

    /**
     * Checks GitHub releases for a new version and updates the updateCheckState in UI state.
     * When [silent] is true, skips the check if a successful check occurred within the last 12 hours
     * and suppresses error states on failure.
     */
    fun checkForUpdates(silent: Boolean = false, nowMs: Long = System.currentTimeMillis()) {
        if (_uiState.value.updateCheckState is UpdateCheckState.Checking) return
        if (silent && checkUpdatesJob?.isActive == true) return
        if (silent) {
            val lastCheck = repository.getLastUpdateCheckTimestamp()
            if (lastCheck > 0L && (nowMs - lastCheck) < UPDATE_CHECK_CACHE_MS) {
                return
            }
        } else {
            checkUpdatesJob?.cancel()
            _uiState.update { it.copy(updateCheckState = UpdateCheckState.Checking) }
        }
        checkUpdatesJob = viewModelScope.launch {
            val result = repository.checkForUpdates()
            result.fold(
                onSuccess = { state ->
                    _uiState.update {
                        it.copy(
                            updateCheckState = state,
                            lastUpdateCheckTimestamp = repository.getLastUpdateCheckTimestamp()
                        )
                    }
                },
                onFailure = { e ->
                    if (!silent) {
                        _uiState.update {
                            it.copy(
                                updateCheckState = UpdateCheckState.Error(e.message ?: "Gagal memeriksa pembaruan"),
                                lastUpdateCheckTimestamp = repository.getLastUpdateCheckTimestamp()
                            )
                        }
                    }
                }
            )
        }
    }

    private companion object {
        const val UPDATE_CHECK_CACHE_MS = 12L * 60L * 60L * 1000L
    }

    fun setActivityLogOpen(open: Boolean) {
        if (!open) {
            _uiState.update { it.copy(isActivityLogOpen = false) }
            return
        }
        val freshLogs = repository.getActivityLogs()
        _uiState.update { it.copy(isActivityLogOpen = true, activityLogs = freshLogs) }
        refreshSchedulerTimeline()
    }

    /**
     * Membaca ulang ledger dan jadwal alarm. Dipanggil saat layar log dibuka dan saat
     * tampilan 24 jam ditutup, karena rotasi membuat Activity dijalankan ulang dan alarm
     * dijadwalkan ulang dengan jitter baru.
     */
    fun refreshSchedulerTimeline() {
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                SchedulerTimelineSnapshot(
                    runs = readSchedulerRuns(),
                    nextTriggerMillis = readNextTriggerMillis(),
                    lastMentorCheckMillis = readLastMentorCheckMillis()
                )
            }
            _uiState.update {
                it.copy(
                    schedulerRuns = snapshot.runs,
                    nextTriggerMillis = snapshot.nextTriggerMillis,
                    lastMentorCheckMillis = snapshot.lastMentorCheckMillis,
                    mentorTtlMillis = AttendanceRepositoryImpl.mentorTtlMillis(it.reminderSettings)
                )
            }
        }
    }

    private data class SchedulerTimelineSnapshot(
        val runs: List<SchedulerRunEvent>,
        val nextTriggerMillis: Long,
        val lastMentorCheckMillis: Long
    )

    private fun readSchedulerRuns(): List<SchedulerRunEvent> = try {
        SchedulerRunStore.get(MagangHubApp.instance).getEvents()
    } catch (_: Throwable) {
        emptyList()
    }

    private fun readNextTriggerMillis(): Long = try {
        AttendanceAlarmScheduler.getNextTriggerMillis(MagangHubApp.instance)
    } catch (_: Throwable) {
        0L
    }

    private fun readLastMentorCheckMillis(): Long = try {
        MagangHubApp.instance.encryptedPreferences.getLastMentorCheckTimestamp()
    } catch (_: Throwable) {
        0L
    }

    fun clearActivityLogs() {
        repository.clearActivityLogs()
        try {
            SchedulerRunStore.get(MagangHubApp.instance).clear()
        } catch (_: Throwable) {
            // Ledger opsional; pembersihan log tetap dianggap berhasil.
        }
        _uiState.update {
            it.copy(
                activityLogs = emptyList(),
                schedulerRuns = emptyList(),
                successMessage = "Log aktivitas dihapus"
            )
        }
    }
    /**
     * Formats the last update check timestamp to a human-readable Indonesian string.
     * Returns "Terakhir dicek hari ini, HH:mm WIB" or "Terakhir dicek dd MMM, HH:mm WIB".
     */
    fun formatLastUpdateCheck(timestamp: Long): String {
        if (timestamp <= 0L) return ""
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(timestamp), wibZoneId)
        val now = ZonedDateTime.now(wibZoneId)
        val timeStr = zdt.format(timeFormatter)
        return if (zdt.toLocalDate() == now.toLocalDate()) {
            "Terakhir dicek hari ini, $timeStr WIB"
        } else {
            val dateStr = zdt.format(DateTimeFormatter.ofPattern("dd MMM", Locale("id", "ID")))
            "Terakhir dicek $dateStr, $timeStr WIB"
        }
    }
}

/**
 * Factory for creating AttendanceViewModel instances with dependency injection.
 */
class AttendanceViewModelFactory(
    private val repository: AttendanceRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(AttendanceViewModel::class.java)) {
            return AttendanceViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}

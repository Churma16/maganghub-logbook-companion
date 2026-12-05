package id.churma.maganghubcompanion.ui.viewmodel

import id.churma.maganghubcompanion.data.model.ActivityLogEntry
import id.churma.maganghubcompanion.data.model.AttendanceCheckResult
import id.churma.maganghubcompanion.data.model.AttendanceHomeData
import id.churma.maganghubcompanion.data.model.AttendanceStatus
import id.churma.maganghubcompanion.data.model.FeedbackRequest
import id.churma.maganghubcompanion.data.model.FeedbackResponse
import id.churma.maganghubcompanion.data.model.FeedbackType
import id.churma.maganghubcompanion.data.model.LegalDocumentType
import id.churma.maganghubcompanion.data.model.MentorSyncResult
import id.churma.maganghubcompanion.data.model.ReminderSettings
import id.churma.maganghubcompanion.data.model.ThemeMode
import id.churma.maganghubcompanion.data.model.UpdateCheckState
import id.churma.maganghubcompanion.data.model.UpdateInfo
import id.churma.maganghubcompanion.data.model.UserProfileData
import id.churma.maganghubcompanion.data.model.UserSession
import id.churma.maganghubcompanion.data.repository.AttendanceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AttendanceViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeAttendanceRepository : AttendanceRepository {
        private val _sessionFlow = MutableStateFlow(UserSession())
        override val sessionFlow: StateFlow<UserSession> = _sessionFlow

        private val _reminderSettingsFlow = MutableStateFlow(ReminderSettings())
        override val reminderSettingsFlow: StateFlow<ReminderSettings> = _reminderSettingsFlow

        private val _themeModeFlow = MutableStateFlow(ThemeMode.SYSTEM)
        override val themeModeFlow: StateFlow<ThemeMode> = _themeModeFlow

        private val _activityLogsFlow = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
        override val activityLogsFlow: StateFlow<List<ActivityLogEntry>> = _activityLogsFlow

        private var cachedHomeData: AttendanceHomeData? = null
        private var cachedStatus: AttendanceStatus = AttendanceStatus.UNKNOWN
        private var cachedTimestamp: Long = 0L
        private var cachedPendingMentorCount: Int = 0
        private var cachedApprovedMentorCount: Int = 0
        private var hasCredentialsSaved: Boolean = false

        override suspend fun login(username: String, password: String): Result<String> {
            _sessionFlow.value = UserSession(username = username, monevAccessToken = "token_abc", isLoggedIn = true)
            hasCredentialsSaved = true
            return Result.success("token_abc")
        }

        override suspend fun checkAttendance(
            forceRefresh: Boolean,
            triggerSource: String?
        ): Result<AttendanceCheckResult> {
            val data = AttendanceHomeData(activeInternship = true, hasAttendance = true, date = "2026-11-24")
            val status = AttendanceStatus.HADIR
            cachedHomeData = data
            cachedStatus = status
            cachedTimestamp = 1732454400000L
            return Result.success(
                AttendanceCheckResult(
                    status = status,
                    data = data,
                    checkedAt = cachedTimestamp,
                    pendingMentorReviewCount = cachedPendingMentorCount,
                    approvedMentorReviewCount = cachedApprovedMentorCount
                )
            )
        }

        override suspend fun syncPendingMentorReviews(
            triggerSource: String?
        ): Result<MentorSyncResult> {
            return Result.success(
                MentorSyncResult(
                    pendingCount = cachedPendingMentorCount,
                    approvedCount = cachedApprovedMentorCount
                )
            )
        }

        override suspend fun logout() {
            _sessionFlow.value = UserSession()
            hasCredentialsSaved = false
            cachedHomeData = null
            cachedStatus = AttendanceStatus.UNKNOWN
            cachedTimestamp = 0L
            cachedPendingMentorCount = 0
            cachedApprovedMentorCount = 0
        }

        override suspend fun updateReminderSettings(settings: ReminderSettings) {
            _reminderSettingsFlow.value = settings
        }

        override suspend fun setThemeMode(themeMode: ThemeMode) {
            _themeModeFlow.value = themeMode
        }

        override suspend fun refreshUserProfile(): Result<UserProfileData> {
            val profile = UserProfileData(name = "Fathan", photoUrl = "https://example.com/photo.jpg")
            _sessionFlow.value = _sessionFlow.value.copy(fullName = profile.name, photoUrl = profile.photoUrl)
            return Result.success(profile)
        }

        override fun getCachedHomeData(): AttendanceHomeData? = cachedHomeData
        override fun getCachedStatus(): AttendanceStatus = cachedStatus
        override fun getLastCheckTimestamp(): Long = cachedTimestamp
        override fun hasSavedCredentials(): Boolean = hasCredentialsSaved

        var submitFeedbackResult: Result<FeedbackResponse> = Result.success(FeedbackResponse(success = true))

        override suspend fun submitFeedback(request: FeedbackRequest): Result<FeedbackResponse> {
            return submitFeedbackResult
        }

        override suspend fun snoozeMentorReminderOneDay() {
            val snoozeUntil = System.currentTimeMillis() + 24 * 60 * 60 * 1000L
            _reminderSettingsFlow.value = _reminderSettingsFlow.value.copy(mentorSnoozedUntil = snoozeUntil)
        }

        override fun getCachedPendingMentorReviewCount(): Int = cachedPendingMentorCount

        fun setCachedPendingMentorReviewCount(count: Int) {
            cachedPendingMentorCount = count
        }

        fun setApprovedMentorReviewCount(count: Int) {
            cachedApprovedMentorCount = count
        }

        private var cachedMentorSyncDebug: String? = null

        override fun getLastMentorSyncDebug(): String? = cachedMentorSyncDebug

        fun setCachedMentorSyncDebug(debug: String?) {
            cachedMentorSyncDebug = debug
        }

        var checkForUpdatesResult: Result<UpdateCheckState> = Result.success(UpdateCheckState.UpToDate)
        var checkForUpdatesCallCount: Int = 0
        private var cachedLastUpdateCheckTimestamp: Long = 0L

        override suspend fun checkForUpdates(): Result<UpdateCheckState> {
            checkForUpdatesCallCount++
            if (checkForUpdatesResult.isSuccess) {
                cachedLastUpdateCheckTimestamp = 1732543200000L
            }
            return checkForUpdatesResult
        }

        override fun getLastUpdateCheckTimestamp(): Long = cachedLastUpdateCheckTimestamp

        fun setLastUpdateCheckTimestamp(timestamp: Long) {
            cachedLastUpdateCheckTimestamp = timestamp
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun testInitialUiState() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        assertFalse(viewModel.uiState.value.isLoggedIn)
        assertEquals(AttendanceStatus.UNKNOWN, viewModel.uiState.value.attendanceStatus)
    }

    @Test
    fun testLoginAndAttendanceCheck() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        viewModel.login("test_intern", "password123")
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isLoggedIn)
        assertEquals("test_intern", viewModel.uiState.value.username)
        assertEquals(AttendanceStatus.HADIR, viewModel.uiState.value.attendanceStatus)
        assertTrue(viewModel.uiState.value.isAttended)
    }

    @Test
    fun testLogoutClearsState() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        viewModel.login("test_user", "pass")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isLoggedIn)

        viewModel.logout()
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isLoggedIn)
        assertEquals(AttendanceStatus.UNKNOWN, viewModel.uiState.value.attendanceStatus)
    }

    @Test
    fun testUpdateReminderSettings() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        val updated = ReminderSettings(startHour = 17, intervalMinutes = 15, isEnabled = true)
        viewModel.updateReminderSettings(updated)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(17, viewModel.uiState.value.reminderSettings.startHour)
        assertEquals(15, viewModel.uiState.value.reminderSettings.intervalMinutes)
        assertNotNull(viewModel.uiState.value.nextReminderFormatted)
    }

    @Test
    fun testUpdateReminderSettingsZeroIntervalFallback() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        val zeroInterval = ReminderSettings(startHour = 0, endHour = 24, intervalMinutes = 0, isEnabled = true)
        viewModel.updateReminderSettings(zeroInterval)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.nextReminderFormatted)
    }

    @Test
    fun testUpdateReminderSettingsMidnightRollover() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        val settings = ReminderSettings(startHour = 16, endHour = 24, intervalMinutes = 30, isEnabled = true)
        viewModel.updateReminderSettings(settings)
        testDispatcher.scheduler.advanceUntilIdle()

        // Simulate 23:45 WIB
        val nearMidnight = java.time.LocalDate.of(2026, 11, 25)
            .atTime(23, 45)
            .atZone(java.time.ZoneId.of("Asia/Jakarta"))
        viewModel.updateNextReminderString(nearMidnight)

        assertEquals("Batas akhir logbook 23:59 WIB", viewModel.uiState.value.nextReminderFormatted)
    }

    @Test
    fun testSubmitFeedbackSuccess() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        viewModel.setFeedbackSheetOpen(true)
        assertTrue(viewModel.uiState.value.isFeedbackSheetOpen)

        var successCalled = false
        viewModel.submitFeedback(
            type = FeedbackType.BUG,
            message = "Ada bug di alarm",
            onSuccess = { successCalled = true }
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(successCalled)
        assertFalse(viewModel.uiState.value.isFeedbackSheetOpen)
        assertFalse(viewModel.uiState.value.isSubmittingFeedback)
        assertEquals("Terima kasih! Masukanmu berhasil dikirim.", viewModel.uiState.value.successMessage)
    }

    @Test
    fun testSubmitFeedbackFailure() = runTest {
        val repo = FakeAttendanceRepository()
        repo.submitFeedbackResult = Result.failure(java.io.IOException("Jaringan bermasalah"))
        val viewModel = AttendanceViewModel(repo)

        viewModel.setFeedbackSheetOpen(true)
        assertTrue(viewModel.uiState.value.isFeedbackSheetOpen)

        var errorCalled = false
        var capturedError: String? = null
        viewModel.submitFeedback(
            type = FeedbackType.BUG,
            message = "Ada bug fatal",
            onError = {
                errorCalled = true
                capturedError = it
            }
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(errorCalled)
        assertEquals("Jaringan bermasalah", capturedError)
        // Sheet stays open on failure so message is not lost
        assertTrue(viewModel.uiState.value.isFeedbackSheetOpen)
        assertFalse(viewModel.uiState.value.isSubmittingFeedback)
        assertEquals("Jaringan bermasalah", viewModel.uiState.value.errorMessage)
    }

    @Test
    fun testSubmitFeedbackEmptyMessageValidation() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        var errorCalled = false
        var errorMessage: String? = null
        viewModel.submitFeedback(
            type = FeedbackType.FEATURE_REQUEST,
            message = "   ",
            onError = {
                errorCalled = true
                errorMessage = it
            }
        )

        assertTrue(errorCalled)
        assertEquals("Masukan tidak boleh kosong", errorMessage)
        assertEquals("Masukan tidak boleh kosong", viewModel.uiState.value.errorMessage)
    }

    @Test
    fun testFormatLastSync() {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        val formattedZero = viewModel.formatLastSync(0L)
        assertEquals("Belum pernah disinkronkan", formattedZero)

        val formattedEpoch = viewModel.formatLastSync(1732454400000L)
        assertTrue(formattedEpoch.contains("WIB"))
    }

    @Test
    fun testUserProfileEmissionUpdatesUiState() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("", viewModel.uiState.value.fullName)
        assertEquals(null, viewModel.uiState.value.photoUrl)

        viewModel.refreshUserProfile()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Fathan", viewModel.uiState.value.fullName)
        assertEquals("https://example.com/photo.jpg", viewModel.uiState.value.photoUrl)
    }

    @Test
    fun testThemeModeSelectionUpdatesUiState() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(ThemeMode.SYSTEM, viewModel.uiState.value.themeMode)

        viewModel.setThemeMode(ThemeMode.DARK)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ThemeMode.DARK, viewModel.uiState.value.themeMode)

        viewModel.setThemeMode(ThemeMode.LIGHT)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ThemeMode.LIGHT, viewModel.uiState.value.themeMode)
    }

    @Test
    fun testThemeModeFromValueParsingAndFallbacks() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromValue("system"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromValue("light"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromValue("dark"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromValue("LIGHT"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromValue("DaRk"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromValue("unknown_mode"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromValue(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromValue(""))
    }

    @Test
    fun testPendingMentorReviewCountUpdatedOnCheck() = runTest {
        val repo = FakeAttendanceRepository()
        repo.setCachedPendingMentorReviewCount(6)
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkAttendanceNow(silent = true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(6, viewModel.uiState.value.pendingMentorReviewCount)
    }

    @Test
    fun testMentorApprovalSuccessMessage_AllApproved() = runTest {
        val repo = FakeAttendanceRepository()
        repo.setCachedPendingMentorReviewCount(0)
        repo.setApprovedMentorReviewCount(2)
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkAttendanceNow(silent = false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Semua logbook (2 laporan) telah disetujui mentor! 🎉", viewModel.uiState.value.successMessage)
    }

    @Test
    fun testMentorApprovalSuccessMessage_SingleAllApproved() = runTest {
        val repo = FakeAttendanceRepository()
        repo.setCachedPendingMentorReviewCount(0)
        repo.setApprovedMentorReviewCount(1)
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkAttendanceNow(silent = false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Logbook kamu telah disetujui mentor! 🎉", viewModel.uiState.value.successMessage)
    }

    @Test
    fun testMentorApprovalSuccessMessage_PartialApproved() = runTest {
        val repo = FakeAttendanceRepository()
        repo.setCachedPendingMentorReviewCount(3)
        repo.setApprovedMentorReviewCount(2)
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkAttendanceNow(silent = true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("2 logbook telah disetujui mentor! 👍", viewModel.uiState.value.successMessage)
    }

    @Test
    fun testSnoozeMentorReminderOneDay() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        val beforeSnooze = System.currentTimeMillis()
        viewModel.snoozeMentorReminderOneDay()
        testDispatcher.scheduler.advanceUntilIdle()

        val snoozedUntil = viewModel.uiState.value.reminderSettings.mentorSnoozedUntil
        assertTrue(snoozedUntil >= beforeSnooze + 23 * 60 * 60 * 1000L)
        assertEquals("Pengingat mentor ditunda 1 hari", viewModel.uiState.value.successMessage)
    }

    @Test
    fun testUpdateMentorReminderSettings() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        val updated = ReminderSettings(
            mentorReminderEnabled = true,
            mentorReviewThresholdDays = 5,
            mentorRepeatIntervalMinutes = 60
        )
        viewModel.updateReminderSettings(updated)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(true, viewModel.uiState.value.reminderSettings.mentorReminderEnabled)
        assertEquals(5, viewModel.uiState.value.reminderSettings.mentorReviewThresholdDays)
        assertEquals(60, viewModel.uiState.value.reminderSettings.mentorRepeatIntervalMinutes)
    }

    @Test
    fun testShowAndDismissLegalDocument() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        assertNull(viewModel.uiState.value.activeLegalDocument)

        viewModel.showLegalDocument(LegalDocumentType.PRIVACY_POLICY)
        assertEquals(LegalDocumentType.PRIVACY_POLICY, viewModel.uiState.value.activeLegalDocument)

        viewModel.showLegalDocument(LegalDocumentType.TERMS_OF_SERVICE)
        assertEquals(LegalDocumentType.TERMS_OF_SERVICE, viewModel.uiState.value.activeLegalDocument)

        viewModel.dismissLegalDocument()
        assertNull(viewModel.uiState.value.activeLegalDocument)
        assertFalse(viewModel.uiState.value.isLoginDialogOpen)
        assertFalse(viewModel.uiState.value.resumeLoginOnLegalDismiss)
    }

    @Test
    fun testShowLegalDocument_FromLoginDialog_PausesAndResumesLoginDialog() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        // 1. User opens Login Dialog
        viewModel.setLoginDialogOpen(true)
        assertTrue(viewModel.uiState.value.isLoginDialogOpen)
        assertFalse(viewModel.uiState.value.resumeLoginOnLegalDismiss)

        // 2. User taps Privacy Policy link from inside Login Dialog
        viewModel.showLegalDocument(LegalDocumentType.PRIVACY_POLICY)
        assertEquals(LegalDocumentType.PRIVACY_POLICY, viewModel.uiState.value.activeLegalDocument)
        assertFalse(viewModel.uiState.value.isLoginDialogOpen)
        assertTrue(viewModel.uiState.value.resumeLoginOnLegalDismiss)

        // 3. User closes Privacy Policy drawer -> Login Dialog automatically resumes
        viewModel.dismissLegalDocument()
        assertNull(viewModel.uiState.value.activeLegalDocument)
        assertTrue(viewModel.uiState.value.isLoginDialogOpen)
        assertFalse(viewModel.uiState.value.resumeLoginOnLegalDismiss)
    }

    @Test
    fun testTestNotificationSheetState() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        assertFalse(viewModel.uiState.value.isTestNotificationSheetOpen)

        viewModel.setTestNotificationSheetOpen(true)
        assertTrue(viewModel.uiState.value.isTestNotificationSheetOpen)

        viewModel.setTestNotificationSheetOpen(false)
        assertFalse(viewModel.uiState.value.isTestNotificationSheetOpen)
    }

    @Test
    fun testCheckForUpdatesAvailable() = runTest {
        val repo = FakeAttendanceRepository()
        val updateInfo = UpdateInfo(
            versionName = "1.1.0",
            changelog = "Pengingat mentor dan mode terang",
            downloadUrl = "https://github.com/example/maganghub.apk"
        )
        repo.checkForUpdatesResult = Result.success(UpdateCheckState.Available(updateInfo))
        val viewModel = AttendanceViewModel(repo)

        assertEquals(UpdateCheckState.Idle, viewModel.uiState.value.updateCheckState)

        viewModel.checkForUpdates()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.updateCheckState is UpdateCheckState.Available)
        val state = viewModel.uiState.value.updateCheckState as UpdateCheckState.Available
        assertEquals("1.1.0", state.updateInfo.versionName)
        assertEquals("Pengingat mentor dan mode terang", state.updateInfo.changelog)
        assertEquals("https://github.com/example/maganghub.apk", state.updateInfo.downloadUrl)
        assertEquals(1732543200000L, viewModel.uiState.value.lastUpdateCheckTimestamp)
    }

    @Test
    fun testCheckForUpdatesUpToDate() = runTest {
        val repo = FakeAttendanceRepository()
        repo.checkForUpdatesResult = Result.success(UpdateCheckState.UpToDate)
        val viewModel = AttendanceViewModel(repo)

        viewModel.checkForUpdates()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(UpdateCheckState.UpToDate, viewModel.uiState.value.updateCheckState)
        assertEquals(1732543200000L, viewModel.uiState.value.lastUpdateCheckTimestamp)
    }

    @Test
    fun testCheckForUpdatesFailure() = runTest {
        val repo = FakeAttendanceRepository()
        repo.checkForUpdatesResult = Result.failure(RuntimeException("Network error"))
        val viewModel = AttendanceViewModel(repo)

        viewModel.checkForUpdates()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.updateCheckState is UpdateCheckState.Error)
        val state = viewModel.uiState.value.updateCheckState as UpdateCheckState.Error
        assertEquals("Network error", state.message)
    }

    @Test
    fun testFormatLastUpdateCheck() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        assertEquals("", viewModel.formatLastUpdateCheck(0L))
        val formatted = viewModel.formatLastUpdateCheck(System.currentTimeMillis())
        assertTrue(formatted.startsWith("Terakhir dicek hari ini"))
        assertTrue(formatted.endsWith("WIB"))
    }

    @Test
    fun testCheckForUpdatesReentranceGuard() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        // Set state to Checking
        viewModel.checkForUpdates()
        assertEquals(UpdateCheckState.Checking, viewModel.uiState.value.updateCheckState)

        // Attempt second check while already Checking - should be ignored
        viewModel.checkForUpdates()
        assertEquals(UpdateCheckState.Checking, viewModel.uiState.value.updateCheckState)

        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(UpdateCheckState.UpToDate, viewModel.uiState.value.updateCheckState)
    }

    @Test
    fun testCheckForUpdatesSilentSkipsWhenWithinCacheWindow() = runTest {
        val repo = FakeAttendanceRepository()
        val now = System.currentTimeMillis()
        repo.setLastUpdateCheckTimestamp(now - 6L * 60L * 60L * 1000L) // 6 hours ago
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, repo.checkForUpdatesCallCount)

        viewModel.checkForUpdates(silent = true, nowMs = now)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, repo.checkForUpdatesCallCount)
    }

    @Test
    fun testCheckForUpdatesSilentRunsWhenCacheExpired() = runTest {
        val repo = FakeAttendanceRepository()
        val lastCheck = System.currentTimeMillis() - 6L * 60L * 60L * 1000L // Within cache during init
        repo.setLastUpdateCheckTimestamp(lastCheck)
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, repo.checkForUpdatesCallCount)

        // Advance simulated clock to exactly 12 hours after lastCheck
        viewModel.checkForUpdates(silent = true, nowMs = lastCheck + 12L * 60L * 60L * 1000L)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repo.checkForUpdatesCallCount)
    }

    @Test
    fun testCheckForUpdatesSilentSuppressesError() = runTest {
        val repo = FakeAttendanceRepository()
        repo.checkForUpdatesResult = Result.failure(RuntimeException("Network error"))
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(UpdateCheckState.Idle, viewModel.uiState.value.updateCheckState)
        assertEquals(0L, viewModel.uiState.value.lastUpdateCheckTimestamp)
    }

    @Test
    fun testCheckForUpdatesManualBypassesCacheWindow() = runTest {
        val repo = FakeAttendanceRepository()
        val now = System.currentTimeMillis()
        repo.setLastUpdateCheckTimestamp(now - 1L * 60L * 60L * 1000L) // 1 hour ago
        val viewModel = AttendanceViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, repo.checkForUpdatesCallCount)

        viewModel.checkForUpdates(silent = false, nowMs = now)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repo.checkForUpdatesCallCount)
    }

    @Test
    fun testSelectTabUpdatesStateFlow() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        assertEquals(0, viewModel.selectedTab.value)

        viewModel.selectTab(1)
        assertEquals(1, viewModel.selectedTab.value)

        viewModel.selectTab(0)
        assertEquals(0, viewModel.selectedTab.value)
    }

    @Test
    fun testOnOpenedFromWidgetSelectsDashboardAndSyncs() = runTest {
        val repo = FakeAttendanceRepository()
        repo.login("test_user", "test_pass")
        val viewModel = AttendanceViewModel(repo)

        // Switch to settings tab
        viewModel.selectTab(1)
        assertEquals(1, viewModel.selectedTab.value)

        // When opened from widget, it switches back to Dashboard and triggers sync
        viewModel.onOpenedFromWidget()
        assertEquals(0, viewModel.selectedTab.value)

        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isChecking)
    }

    @Test
    fun testOnOpenedFromWidgetWithoutCredentialsSelectsDashboardAndDoesNotCheck() = runTest {
        val repo = FakeAttendanceRepository()
        // No login, hasSavedCredentials() is false
        val viewModel = AttendanceViewModel(repo)

        viewModel.selectTab(1)
        assertEquals(1, viewModel.selectedTab.value)

        viewModel.onOpenedFromWidget()
        assertEquals(0, viewModel.selectedTab.value)

        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isChecking)
    }

    @Test
    fun testUpdateReminderSettingsUpdatesStateAndFlow() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        val newSettings = ReminderSettings(
            workStartHour = 10,
            workStartMinute = 30,
            startHour = 17,
            intervalMinutes = 15
        )

        viewModel.updateReminderSettings(newSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(10, viewModel.uiState.value.reminderSettings.workStartHour)
        assertEquals(30, viewModel.uiState.value.reminderSettings.workStartMinute)
        assertEquals(17, viewModel.uiState.value.reminderSettings.startHour)
        assertEquals(15, viewModel.uiState.value.reminderSettings.intervalMinutes)
    }

    @Test
    fun testSnoozeMentorReminderOneDaySetsSuccessMessage() = runTest {
        val repo = FakeAttendanceRepository()
        val viewModel = AttendanceViewModel(repo)

        viewModel.snoozeMentorReminderOneDay()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Pengingat mentor ditunda 1 hari", viewModel.uiState.value.successMessage)
    }
}

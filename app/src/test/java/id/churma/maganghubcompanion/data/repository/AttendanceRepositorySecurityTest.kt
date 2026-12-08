package id.churma.maganghubcompanion.data.repository

import android.content.SharedPreferences
import id.churma.maganghubcompanion.data.api.AttendanceItem
import id.churma.maganghubcompanion.data.api.ForbiddenException
import id.churma.maganghubcompanion.data.api.MagangHubApiClient
import id.churma.maganghubcompanion.data.api.RateLimitedException
import id.churma.maganghubcompanion.data.api.UnauthorizedSessionException
import id.churma.maganghubcompanion.data.model.AttendanceHomeData
import id.churma.maganghubcompanion.data.model.UserProfileData
import id.churma.maganghubcompanion.data.storage.EncryptedPreferences
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttendanceRepositorySecurityTest {

    @Test
    fun testMaskUsername() {
        assertEquals("***", AttendanceRepositoryImpl.maskUsername(""))
        assertEquals("***", AttendanceRepositoryImpl.maskUsername("   "))
        assertEquals("***", AttendanceRepositoryImpl.maskUsername("a"))
        assertEquals("***", AttendanceRepositoryImpl.maskUsername("abc"))
        assertEquals("***", AttendanceRepositoryImpl.maskUsername("user"))
        assertEquals("***5678", AttendanceRepositoryImpl.maskUsername("12345678"))
        assertEquals("***0001", AttendanceRepositoryImpl.maskUsername("3171012345670001"))
        assertEquals("***.com", AttendanceRepositoryImpl.maskUsername("john.doe@example.com"))
    }

    @Test
    fun testIsMentorCheckDue_3HourTtl() {
        val ttl = AttendanceRepositoryImpl.MENTOR_CHECK_TTL_MILLIS
        // Realistic epoch millis (1.7 trillion ms) so now - ttl is strictly positive
        val now = 1_700_000_000_000L

        // Never checked before (0L) -> due immediately
        assertTrue(AttendanceRepositoryImpl.isMentorCheckDue(now, 0L))

        // Less than 3 hours (e.g. 1 hour, 2.5 hours, or 1 ms before ttl) -> not due
        assertFalse(AttendanceRepositoryImpl.isMentorCheckDue(now, now - (60 * 60 * 1000L)))
        assertFalse(AttendanceRepositoryImpl.isMentorCheckDue(now, now - (150 * 60 * 1000L)))
        assertFalse(AttendanceRepositoryImpl.isMentorCheckDue(now, now - (ttl - 1L)))

        // Exactly 3 hours -> due
        assertTrue(AttendanceRepositoryImpl.isMentorCheckDue(now, now - ttl))

        // More than 3 hours (e.g. 4 hours) -> due
        assertTrue(AttendanceRepositoryImpl.isMentorCheckDue(now, now - (4 * 60 * 60 * 1000L)))

        // Clock adjusted backwards (lastCheck is in the future relative to now) -> due
        assertTrue(AttendanceRepositoryImpl.isMentorCheckDue(now, now + 1000L))
    }

    @Test
    fun testResolveEffectiveEndDate() {
        // Today earlier than internship end date -> uses today
        assertEquals(
            "2026-11-27",
            AttendanceRepositoryImpl.resolveEffectiveEndDate(
                todayDate = "2026-11-27",
                internshipEndDate = "2027-02-09"
            )
        )

        // Today later than internship end date -> caps at internship end date
        assertEquals(
            "2027-02-09",
            AttendanceRepositoryImpl.resolveEffectiveEndDate(
                todayDate = "2027-03-01",
                internshipEndDate = "2027-02-09"
            )
        )

        // Today missing -> fallback to internship end date
        assertEquals(
            "2027-02-09",
            AttendanceRepositoryImpl.resolveEffectiveEndDate(
                todayDate = null,
                internshipEndDate = "2027-02-09"
            )
        )

        // Internship end date missing -> fallback to today
        assertEquals(
            "2026-11-27",
            AttendanceRepositoryImpl.resolveEffectiveEndDate(
                todayDate = "2026-11-27",
                internshipEndDate = null
            )
        )

        // Both missing -> null
        assertEquals(
            null,
            AttendanceRepositoryImpl.resolveEffectiveEndDate(
                todayDate = null,
                internshipEndDate = null
            )
        )
    }

    @Test
    fun testIsRecoverableWithFallback() {
        // Coroutine cancellation must never be swallowed or retried
        assertFalse(AttendanceRepositoryImpl.isRecoverableWithFallback(kotlinx.coroutines.CancellationException("Job cancelled")))

        // Expired auth or rate limiting cannot be recovered by changing query params
        assertFalse(AttendanceRepositoryImpl.isRecoverableWithFallback(id.churma.maganghubcompanion.data.api.UnauthorizedSessionException("Session expired")))
        assertFalse(AttendanceRepositoryImpl.isRecoverableWithFallback(RateLimitedException(60)))

        // Network connection / timeout failures cannot be recovered by changing query params
        assertFalse(AttendanceRepositoryImpl.isRecoverableWithFallback(java.net.SocketTimeoutException("Read timed out")))
        assertFalse(AttendanceRepositoryImpl.isRecoverableWithFallback(java.net.UnknownHostException("Unable to resolve host")))
        assertFalse(AttendanceRepositoryImpl.isRecoverableWithFallback(java.net.ConnectException("Connection refused")))

        // Server query errors (e.g. 400 Bad Request, 422 Unprocessable, 500 internal error) ARE candidates for fallback
        assertTrue(AttendanceRepositoryImpl.isRecoverableWithFallback(java.io.IOException("HTTP 400 Bad Request")))
        assertTrue(AttendanceRepositoryImpl.isRecoverableWithFallback(java.io.IOException("HTTP 422 Unprocessable Entity")))
        assertTrue(AttendanceRepositoryImpl.isRecoverableWithFallback(java.io.IOException("HTTP 500 Internal Server Error")))
        assertTrue(AttendanceRepositoryImpl.isRecoverableWithFallback(com.google.gson.JsonParseException("Malformed JSON")))
    }

    @Test
    fun testSyncPendingMentorReviews_SuccessUpdatesCountAndTimestamp() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"data":[{"date":"2026-12-01","approval_status":"SUBMITTED","status":"PRESENT"},{"date":"2026-12-02","approval_status":"APPROVED","status":"PRESENT"}]}""")
        )
        server.start()
        try {
            val prefs = createInMemoryEncryptedPrefs(token = "valid_token")
            val repo = AttendanceRepositoryImpl(
                apiClient = MagangHubApiClient(apiBaseUrl = server.url("/").toString().trimEnd('/')),
                storage = prefs
            )

            val result = repo.syncPendingMentorReviews(triggerSource = "mentor_periodic")

            assertTrue(result.isSuccess)
            assertEquals(1, result.getOrNull()?.pendingCount)
            assertEquals(1, prefs.getPendingMentorReviewCount())
            assertTrue(prefs.getLastMentorCheckTimestamp() > 0L)
            assertEquals(1, server.requestCount)
            assertEquals("mentor.check", prefs.getActivityLogs().firstOrNull()?.eventCode)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testSyncPendingMentorReviews_RateLimitedPropagatesFailureWithoutRetriesOrTimestampUpdate() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "120"))
        server.start()
        try {
            val prefs = createInMemoryEncryptedPrefs(token = "valid_token")
            prefs.saveLastMentorCheckTimestamp(12345L)
            val repo = AttendanceRepositoryImpl(
                apiClient = MagangHubApiClient(apiBaseUrl = server.url("/").toString().trimEnd('/')),
                storage = prefs
            )

            val result = repo.syncPendingMentorReviews(triggerSource = "mentor_periodic")

            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is RateLimitedException)
            assertEquals(12345L, prefs.getLastMentorCheckTimestamp())
            // Must not retry across fallback tiers on HTTP 429
            assertEquals(1, server.requestCount)
            assertEquals("mentor.request", prefs.getActivityLogs().firstOrNull()?.eventCode)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testSyncPendingMentorReviews_ServerErrorPropagatesFailureAndPreservesTimestamp() = runTest {
        val server = MockWebServer()
        repeat(4) {
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"message":"Internal Server Error"}"""))
        }
        server.start()
        try {
            val prefs = createInMemoryEncryptedPrefs(token = "valid_token")
            prefs.saveLastMentorCheckTimestamp(54321L)
            val repo = AttendanceRepositoryImpl(
                apiClient = MagangHubApiClient(apiBaseUrl = server.url("/").toString().trimEnd('/')),
                storage = prefs
            )

            val result = repo.syncPendingMentorReviews(triggerSource = "periodic")

            assertTrue(result.isFailure)
            assertEquals(54321L, prefs.getLastMentorCheckTimestamp())
            assertEquals("mentor.request", prefs.getActivityLogs().firstOrNull()?.eventCode)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testConcurrentUnauthorized_RefreshesSsoOnlyOnce() = runTest {
        val prefs = createInMemoryEncryptedPrefs(token = "expired_token").apply {
            saveCredentials("3171012345670001", "secret")
            saveUserProfile(
                fullName = "Test User",
                photoUrl = null,
                participantId = "pid-1",
                internshipStartDate = "2026-10-01",
                internshipEndDate = "2027-02-01"
            )
        }
        val loginCount = AtomicInteger(0)
        val fakeApiClient = object : MagangHubApiClient() {
            override suspend fun loginWithCredentials(username: String, password: String): String {
                loginCount.incrementAndGet()
                delay(50)
                return "fresh_token"
            }

            override suspend fun fetchUserProfile(monevAccessToken: String): UserProfileData {
                return UserProfileData(
                    id = "pid-1",
                    name = "Test User",
                    photoUrl = null,
                    internshipStartDate = "2026-10-01",
                    internshipEndDate = "2027-02-01"
                )
            }

            override suspend fun fetchTodayAttendanceStatus(monevAccessToken: String): AttendanceHomeData {
                if (monevAccessToken == "expired_token") {
                    delay(30)
                    throw UnauthorizedSessionException("401")
                }
                return AttendanceHomeData(
                    date = "2026-12-08",
                    activeInternship = true,
                    hasAttendance = true
                )
            }

            override suspend fun fetchAttendances(
                monevAccessToken: String,
                participantId: String?,
                startDate: String?,
                endDate: String?,
                limit: Int
            ): List<AttendanceItem> {
                if (monevAccessToken == "expired_token") {
                    delay(30)
                    throw UnauthorizedSessionException("401")
                }
                return emptyList()
            }
        }
        val repo = AttendanceRepositoryImpl(apiClient = fakeApiClient, storage = prefs)

        val (checkRes, mentorRes) = awaitAll(
            async { repo.checkAttendance(forceRefresh = true, triggerSource = "widget") },
            async { repo.syncPendingMentorReviews(triggerSource = "mentor_periodic") }
        )

        assertTrue(checkRes.isSuccess)
        assertTrue(mentorRes.isSuccess)
        assertEquals(1, loginCount.get())
        val ssoRefreshLogs = prefs.getActivityLogs().filter { it.eventCode == "sso.refresh" }
        assertEquals(1, ssoRefreshLogs.size)
    }

    @Test
    fun testSsoSlidingCooldown_EscalatesAndResets() {
        val prefs = createInMemoryEncryptedPrefs(token = "t")
        val t0 = 1_700_000_000_000L

        assertFalse(prefs.isSsoInCooldown(t0))

        // Failure 1: 15 min
        assertEquals(t0 + 15 * 60_000L, prefs.recordSsoTransientBlock(nowMillis = t0))
        assertTrue(prefs.isSsoInCooldown(t0 + 14 * 60_000L))
        assertFalse(prefs.isSsoInCooldown(t0 + 15 * 60_000L))

        // Failure 2: 30 min
        assertEquals(t0 + 30 * 60_000L, prefs.recordSsoTransientBlock(nowMillis = t0))
        // Failure 3: 60 min
        assertEquals(t0 + 60 * 60_000L, prefs.recordSsoTransientBlock(nowMillis = t0))
        // Failure 4+: 180 min cap
        assertEquals(t0 + 180 * 60_000L, prefs.recordSsoTransientBlock(nowMillis = t0))
        assertEquals(t0 + 180 * 60_000L, prefs.recordSsoTransientBlock(nowMillis = t0))

        prefs.resetSsoCooldown()
        assertEquals(0, prefs.getSsoConsecutiveFailures())
        assertFalse(prefs.isSsoInCooldown(t0))
    }

    @Test
    fun testSso403_TriggersCooldownForAutomaticChecksButAllowsManualRetry() = runTest {
        val prefs = createInMemoryEncryptedPrefs(token = "expired_token").apply {
            saveCredentials("3171012345670001", "secret")
        }
        val loginAttempts = AtomicInteger(0)
        val fakeApiClient = object : MagangHubApiClient() {
            override suspend fun loginWithCredentials(username: String, password: String): String {
                val attempt = loginAttempts.incrementAndGet()
                if (attempt == 1) {
                    throw ForbiddenException("Step 2 failed with status 403: <!DOCTYPE html> <!--[if lt IE")
                }
                return "fresh_token"
            }

            override suspend fun fetchUserProfile(monevAccessToken: String): UserProfileData =
                UserProfileData(id = "pid-1", name = "Test User")

            override suspend fun fetchTodayAttendanceStatus(monevAccessToken: String): AttendanceHomeData {
                if (monevAccessToken == "expired_token") {
                    throw UnauthorizedSessionException("401")
                }
                return AttendanceHomeData(date = "2026-12-09", activeInternship = true, hasAttendance = true)
            }

            override suspend fun fetchAttendances(
                monevAccessToken: String,
                participantId: String?,
                startDate: String?,
                endDate: String?,
                limit: Int
            ): List<AttendanceItem> = emptyList()
        }
        val repo = AttendanceRepositoryImpl(apiClient = fakeApiClient, storage = prefs)

        // 1. Automatic check hits 403 -> enters cooldown & logs sanitized http=403
        val first = repo.checkAttendance(forceRefresh = false, triggerSource = "periodic")
        assertTrue(first.isFailure)
        assertTrue(first.exceptionOrNull() is ForbiddenException)
        assertTrue(prefs.isSsoInCooldown())
        assertEquals(1, loginAttempts.get())
        val firstLog = prefs.getActivityLogs().firstOrNull()
        assertTrue(firstLog?.rawDetails?.contains("err=http=403") == true)

        // 2. Subsequent automatic check is skipped with RateLimitedException without hitting SSO
        val second = repo.checkAttendance(forceRefresh = false, triggerSource = "alarm")
        assertTrue(second.isFailure)
        assertTrue(second.exceptionOrNull() is RateLimitedException)
        assertEquals(1, loginAttempts.get())

        // 3. Manual/widget check bypasses cooldown, succeeds, and resets cooldown
        val manual = repo.checkAttendance(forceRefresh = true, triggerSource = "widget")
        assertTrue(manual.isSuccess)
        assertEquals(2, loginAttempts.get())
        assertFalse(prefs.isSsoInCooldown())
    }

    @Test
    fun testMockWebServer_Sso403SlidingCooldownSimulation() = runTest {
        val server = MockWebServer()
        // Wave 1 (periodic): home 401 -> SSO Step 1 403 Cloudflare HTML
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Unauthorized"}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("<!DOCTYPE html> <!--[if lt IE 9]>Cloudflare Block<![endif]-->"))
        // Wave 2 (alarm during cooldown): home 401 -> MUST NOT hit SSO Step 1
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Unauthorized"}"""))
        // Wave 3 (manual widget retry): home 401 -> SSO Step 1 403 -> escalates failure count to 2 (30m)
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Unauthorized"}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("<!DOCTYPE html> <!--[if lt IE 9]>Cloudflare Block<![endif]-->"))
        server.start()

        try {
            val prefs = createInMemoryEncryptedPrefs(token = "expired_token").apply {
                saveCredentials("3171012345670001", "secret")
            }
            val repo = AttendanceRepositoryImpl(
                apiClient = MagangHubApiClient(apiBaseUrl = server.url("/").toString().trimEnd('/')),
                storage = prefs
            )

            // Wave 1: periodic hits 403 -> cooldown #1 (15m)
            val wave1 = repo.checkAttendance(forceRefresh = false, triggerSource = "periodic")
            assertTrue(wave1.isFailure)
            assertTrue(wave1.exceptionOrNull() is ForbiddenException)
            assertEquals(2, server.requestCount)
            assertEquals(1, prefs.getSsoConsecutiveFailures())
            assertTrue(prefs.isSsoInCooldown())
            val log1 = prefs.getActivityLogs().firstOrNull()
            assertTrue(log1?.rawDetails?.contains("err=http=403") == true)

            // Wave 2: alarm during cooldown -> blocked locally before hitting SSO
            val wave2 = repo.checkAttendance(forceRefresh = false, triggerSource = "alarm")
            assertTrue(wave2.isFailure)
            assertTrue(wave2.exceptionOrNull() is RateLimitedException)
            assertEquals(3, server.requestCount) // only home 401, zero SSO requests
            val log2 = prefs.getActivityLogs().firstOrNull()
            assertTrue(log2?.rawDetails?.contains("err=http=429") == true)

            // Wave 3: manual widget retry -> hits 403 -> escalates to failure #2 (30m)
            val beforeWave3 = System.currentTimeMillis()
            val wave3 = repo.checkAttendance(forceRefresh = true, triggerSource = "widget")
            assertTrue(wave3.isFailure)
            assertTrue(wave3.exceptionOrNull() is ForbiddenException)
            assertEquals(5, server.requestCount)
            assertEquals(2, prefs.getSsoConsecutiveFailures())
            assertTrue(prefs.getSsoCooldownUntil() - beforeWave3 >= 29 * 60_000L)
        } finally {
            server.shutdown()
        }
    }

    private fun createInMemoryEncryptedPrefs(token: String): EncryptedPreferences {
        val data = ConcurrentHashMap<String, Any?>()
        val prefs = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = synchronized(data) { data.toMutableMap() }
            override fun getString(key: String?, defValue: String?): String? = key?.let { data[it] as? String } ?: defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = key?.let { data[it] as? Int } ?: defValue
            override fun getLong(key: String?, defValue: Long): Long = key?.let { data[it] as? Long } ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float = key?.let { data[it] as? Float } ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = key?.let { data[it] as? Boolean } ?: defValue
            override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                private val temp = mutableMapOf<String, Any?>()
                private val removed = mutableSetOf<String>()
                private var clearAll = false
                override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { temp[key] = value }
                override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = this
                override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { temp[key] = value }
                override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { temp[key] = value }
                override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { temp[key] = value }
                override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { temp[key] = value }
                override fun remove(key: String): SharedPreferences.Editor = apply { removed.add(key) }
                override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
                override fun commit(): Boolean { apply(); return true }
                override fun apply() {
                    synchronized(data) {
                        if (clearAll) data.clear()
                        removed.forEach { data.remove(it) }
                        temp.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
                    }
                }
            }
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        }
        return EncryptedPreferences(prefsOverride = prefs).apply {
            saveAccessToken(token)
        }
    }
}

package id.churma.maganghubcompanion.background

import id.churma.maganghubcompanion.data.model.ReminderSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlwaysOnServiceTest {

    @Test
    fun testAlwaysOnDisabledByDefault() {
        val settings = ReminderSettings()
        assertFalse(settings.alwaysOnServiceEnabled)
    }

    @Test
    fun testShouldStartService_OnlyWhenEnabledAndLoggedIn() {
        assertFalse(AlwaysOnService.shouldStartService(alwaysOnEnabled = false, hasCredentials = false))
        assertFalse(AlwaysOnService.shouldStartService(alwaysOnEnabled = false, hasCredentials = true))
        assertFalse(AlwaysOnService.shouldStartService(alwaysOnEnabled = true, hasCredentials = false))
        assertTrue(AlwaysOnService.shouldStartService(alwaysOnEnabled = true, hasCredentials = true))
    }
}

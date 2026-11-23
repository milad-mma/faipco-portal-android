package ir.faipco.portal

import android.Manifest
import android.app.Application
import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class NotificationOnboardingTest {
    private lateinit var app: Application

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test fun firstRunAsksRegardlessOfMasterFeatureToggle() {
        Prefs.setFeatureEnabled(app, false)
        assertTrue(NotificationOnboarding.shouldPrompt(app))
        Prefs.setFeatureEnabled(app, true)
        assertTrue(NotificationOnboarding.shouldPrompt(app))
    }

    @Test fun existingGrantDoesNotRequestAgain() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(NotificationOnboarding.shouldPrompt(app))
    }

    @Test fun requestIsRememberedEvenWhenUserDeclines() {
        assertTrue(NotificationOnboarding.shouldPrompt(app))
        NotificationOnboarding.markPrompted(app)
        assertTrue(NotificationOnboarding.wasPrompted(app))
        assertFalse(NotificationOnboarding.shouldPrompt(app))
    }

    @Test
    @Config(sdk = [32])
    fun androidTwelveDoesNotRequestUnavailableRuntimePermission() {
        assertFalse(NotificationOnboarding.shouldPrompt(app))
    }
}

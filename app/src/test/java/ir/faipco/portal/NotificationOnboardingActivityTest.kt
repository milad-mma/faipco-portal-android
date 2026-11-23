package ir.faipco.portal

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** The feature can be disabled while Web Push still needs initial Android consent. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class NotificationOnboardingActivityTest {
    private lateinit var app: Application
    private lateinit var cache: FeatureRefreshCache

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        val store = app.getSharedPreferences("notification_onboarding_auth_test", Context.MODE_PRIVATE)
        store.edit().clear().commit()
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        cache = Work::class.java.getDeclaredField("featureRefreshCache")
            .apply { isAccessible = true }.get(null) as FeatureRefreshCache
        cache.invalidate()
        Prefs.setFeatureEnabled(app, false)
        cache.record(Clock.elapsed(), FeatureSettings(false))
    }

    @After fun tearDown() {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, null)
        cache.invalidate()
    }

    private fun start() = Robolectric.buildActivity(
        SetupActivity::class.java,
        Intent(app, SetupActivity::class.java)
            .putExtra(SetupActivity.EXTRA_ONBOARDING, true)
            .putExtra(SetupActivity.EXTRA_AUTO_REQUEST_NOTIFICATIONS, true),
    )
        // onResume() schedules the first-run permission request via screen.post.
        // In Robolectric, a resumed Activity has no attached window until visible().
        // Without this step the View's pending Runnable never reaches the main looper.
        .create().start().resume().visible()

    @Test fun disabledNativeFeatureStillShowsRuntimePromptAndEntersPortalAfterGrant() {
        val controller = start()
        val activity = controller.get()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val request = shadowOf(activity).lastRequestedPermission
            assertNotNull("Android 13+ prompt must be issued even when native feature is OFF", request)
            assertArrayEquals(arrayOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions)
            assertTrue(NotificationOnboarding.wasPrompted(app))
            assertFalse(activity.isFinishing)

            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
            activity.onRequestPermissionsResult(
                request.requestCode, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED),
            )
            assertTrue(activity.isFinishing)
            assertEquals(
                MainLauncherActivity::class.java.name,
                shadowOf(activity).nextStartedActivity.component?.className,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun denyingNotificationsDoesNotLoopAndStillOpensPortalWhenFeatureOff() {
        val controller = start()
        val activity = controller.get()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val request = shadowOf(activity).lastRequestedPermission
            assertNotNull(request)
            activity.onRequestPermissionsResult(
                request.requestCode, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED),
            )
            assertTrue(activity.isFinishing)
            assertFalse(NotificationOnboarding.shouldPrompt(app))
            assertEquals(
                MainLauncherActivity::class.java.name,
                shadowOf(activity).nextStartedActivity.component?.className,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }
}

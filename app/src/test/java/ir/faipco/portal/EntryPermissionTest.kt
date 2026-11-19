package ir.faipco.portal

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.location.LocationManager
import org.json.JSONObject
import org.junit.After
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
class EntryPermissionTest {
    private lateinit var app: Application
    private lateinit var notifications: NotificationManager
    private lateinit var location: LocationManager

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        location = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        app.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        val protectedStore = app.getSharedPreferences("faipco_entry_auth_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        setProtectedStore(protectedStore)
        shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        shadowOf(location).setLocationEnabled(false)
        setNotifications(false)
    }

    @After
    fun tearDown() {
        setProtectedStore(null)
    }

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
    }

    private fun setNotifications(enabled: Boolean) {
        if (enabled) shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        else shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notifications).setNotificationsEnabled(enabled)
    }

    private fun grantAllRequiredPermissions() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        shadowOf(location).setLocationEnabled(true)
        setNotifications(true)
    }

    @Test
    fun optionalLocationAllowsEntryWithBothLocationPermissionsDeniedAndGpsOff() {
        setNotifications(true)

        assertFalse(DeviceState.fineLocation(app))
        assertFalse(DeviceState.backgroundLocation(app))
        assertFalse(DeviceState.locationEnabled(app))
        assertFalse(DeviceState.locationReady(app))
        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
    }

    @Test
    fun notificationsRemainRequiredEvenWhenLocationIsOptionalAndReady() {
        grantAllRequiredPermissions()
        setNotifications(false)

        assertTrue(DeviceState.locationReady(app))
        assertFalse(DeviceState.notifications(app))
        assertFalse(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
        assertFalse(DeviceState.requiredGranted(app, requireLocationOnEntry = true))
    }

    @Test
    fun restoredLocationRequirementRejectsMissingPrecisePermission() {
        grantAllRequiredPermissions()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        assertFalse(DeviceState.fineLocation(app))
        assertTrue(DeviceState.backgroundLocation(app))
        assertTrue(DeviceState.locationEnabled(app))
        assertFalse(DeviceState.requiredGranted(app, requireLocationOnEntry = true))
        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
    }

    @Test
    fun restoredLocationRequirementRejectsMissingBackgroundPermission() {
        grantAllRequiredPermissions()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

        assertTrue(DeviceState.fineLocation(app))
        assertFalse(DeviceState.backgroundLocation(app))
        assertTrue(DeviceState.locationEnabled(app))
        assertFalse(DeviceState.requiredGranted(app, requireLocationOnEntry = true))
        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
    }

    @Test
    fun restoredLocationRequirementRejectsDisabledLocationService() {
        grantAllRequiredPermissions()
        shadowOf(location).setLocationEnabled(false)

        assertTrue(DeviceState.fineLocation(app))
        assertTrue(DeviceState.backgroundLocation(app))
        assertFalse(DeviceState.locationEnabled(app))
        assertFalse(DeviceState.requiredGranted(app, requireLocationOnEntry = true))
        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
    }

    @Test
    fun restoredLocationRequirementAllowsEntryWhenEveryRequirementIsReady() {
        grantAllRequiredPermissions()

        assertTrue(DeviceState.locationReady(app))
        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = true))
        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
    }

    @Test
    fun defaultEntryPredicateUsesBundledEffectivePolicyWithoutChangingPermissionState() {
        setNotifications(true)

        val expected = PermissionPolicy.bundled().required.all {
            !DeviceState.applicable(app, it) || DeviceState.permissionGranted(app, it)
        }
        assertEquals(expected, DeviceState.requiredGranted(app))
        assertFalse(DeviceState.fineLocation(app))
        assertFalse(DeviceState.backgroundLocation(app))
        assertFalse(DeviceState.locationEnabled(app))
    }

    @Test
    fun admittedUserStillReportsDeniedLocationAndInactiveMonitoringTruthfully() {
        setNotifications(true)
        // A previously registered generation cannot make missing current permissions true.
        Prefs.setRegistration(app, "test-device-token", 11L)
        val owner = Prefs.session(app)!!
        assertTrue(Prefs.setGeofenceConfig(app, JSONObject().put("version", "cached"), owner))
        assertNotNull(Prefs.beginGeofenceRegistration(app, owner))
        Prefs.setRegistered(app, "cached", 3, "platform")

        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
        val status = DeviceState.statusJson(app)

        assertFalse(status.getBoolean("fine_location"))
        assertFalse(status.getBoolean("background_location"))
        assertFalse(status.getBoolean("location_enabled"))
        assertTrue(status.getBoolean("notifications"))
        assertFalse(status.getBoolean("geofences_registered"))
        assertEquals(0, status.getInt("geofence_count"))
    }

    @Test
    fun foregroundOnlyPermissionRemainsDistinctFromBackgroundPermissionInStatus() {
        setNotifications(true)
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        shadowOf(location).setLocationEnabled(true)

        assertTrue(DeviceState.requiredGranted(app, requireLocationOnEntry = false))
        assertFalse(DeviceState.locationReady(app))
        val status = DeviceState.statusJson(app)

        assertTrue(status.getBoolean("fine_location"))
        assertFalse(status.getBoolean("background_location"))
        assertTrue(status.getBoolean("location_enabled"))
        assertFalse(status.getBoolean("geofences_registered"))
        assertEquals(0, status.getInt("geofence_count"))
    }
}

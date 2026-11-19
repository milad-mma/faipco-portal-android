package ir.faipco.portal

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class PermissionGateTest {
    private lateinit var app: Application
    private lateinit var notifications: NotificationManager
    private lateinit var location: LocationManager
    private lateinit var power: PowerManager
    private lateinit var manufacturer: String

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        location = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        manufacturer = Build.MANUFACTURER
        app.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        val protectedStore = app.getSharedPreferences("permission_gate_auth_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        setProtectedStore(protectedStore)
        shadowOf(app).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        shadowOf(location).setLocationEnabled(false)
        shadowOf(notifications).setNotificationsEnabled(false)
        shadowOf(power).setIgnoringBatteryOptimizations(app.packageName, false)
    }

    @After
    fun tearDown() {
        setProtectedStore(null)
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", manufacturer)
    }

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
    }

    private fun requireOnly(vararg required: AppPermission) {
        Prefs.applyFeatureSettings(
            app,
            FeatureSettings(true, PermissionPolicyUpdate.Replace(PermissionPolicy.of(required.toSet()))),
        )
    }

    private fun grantForeground() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    @Test
    fun optionalRequirementsAdmitEntryWithoutFakingActualPermissionStatus() {
        requireOnly()
        assertTrue(DeviceState.requiredGranted(app))
        val status = DeviceState.statusJson(app)
        listOf("fine_location", "background_location", "location_enabled", "notifications", "battery_unrestricted")
            .forEach { assertFalse(it, status.getBoolean(it)) }
        assertFalse(status.getBoolean("geofences_registered"))
        assertFalse(status.has("autostart"))
    }

    @Test
    fun requiredNotificationsStayIndependentOfOptionalLocation() {
        requireOnly(AppPermission.NOTIFICATIONS)
        assertFalse(DeviceState.requiredGranted(app))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notifications).setNotificationsEnabled(true)
        assertTrue(DeviceState.requiredGranted(app))
        assertFalse(DeviceState.locationReady(app))
    }

    @Test
    fun foregroundOnlyRequirementDoesNotForceBackgroundGpsOrNotifications() {
        requireOnly(AppPermission.FINE_LOCATION)
        assertFalse(DeviceState.requiredGranted(app))
        grantForeground()
        assertTrue(DeviceState.requiredGranted(app))
        assertFalse(DeviceState.backgroundLocation(app))
        assertFalse(DeviceState.locationEnabled(app))
        assertFalse(DeviceState.notifications(app))
    }

    @Test
    fun requiredBackgroundNeedsBothActualLocationGrantsOnCurrentAndroid() {
        requireOnly(AppPermission.BACKGROUND_LOCATION)
        assertFalse(DeviceState.requiredGranted(app))
        grantForeground()
        assertFalse(DeviceState.requiredGranted(app))
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        assertTrue(DeviceState.requiredGranted(app))
        assertFalse(DeviceState.locationEnabled(app))
    }

    @Test
    @Config(sdk = [28])
    fun preAndroidTenSkipsSeparateBackgroundRowButStillRequiresForegroundDependency() {
        requireOnly(AppPermission.BACKGROUND_LOCATION)
        assertFalse(DeviceState.applicable(app, AppPermission.BACKGROUND_LOCATION))
        assertTrue(PermissionPolicy.current(app).isRequired(AppPermission.FINE_LOCATION))
        assertFalse(DeviceState.requiredGranted(app))
        grantForeground()
        assertTrue(DeviceState.requiredGranted(app))
        assertTrue(DeviceState.backgroundLocation(app))
    }

    @Test
    fun locationServicesRequirementChecksDeviceSettingWithoutInventingAPermissionGrant() {
        requireOnly(AppPermission.LOCATION_ENABLED)
        assertFalse(DeviceState.requiredGranted(app))
        shadowOf(location).setLocationEnabled(true)
        assertTrue(DeviceState.requiredGranted(app))
        assertFalse(DeviceState.fineLocation(app))
        assertFalse(DeviceState.backgroundLocation(app))
    }

    @Test
    fun batteryRequirementTracksRealOptimizationExemption() {
        requireOnly(AppPermission.BATTERY_UNRESTRICTED)
        assertFalse(DeviceState.requiredGranted(app))
        shadowOf(power).setIgnoringBatteryOptimizations(app.packageName, true)
        assertTrue(DeviceState.requiredGranted(app))
        assertTrue(DeviceState.statusJson(app).getBoolean("battery_unrestricted"))
    }

    @Test
    fun autostartRequirementIsNotAppliedToUnrelatedManufacturers() {
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", "Google")
        requireOnly(AppPermission.AUTOSTART)
        assertFalse(DeviceState.applicable(app, AppPermission.AUTOSTART))
        assertFalse(DeviceState.permissionGranted(app, AppPermission.AUTOSTART))
        assertTrue(DeviceState.requiredGranted(app))
    }

    @Test
    fun applicableAutostartUsesSelfConfirmationAndNeverClaimsVerifiedServerPermission() {
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", "XIAOMI")
        requireOnly(AppPermission.AUTOSTART)
        assertTrue(DeviceState.applicable(app, AppPermission.AUTOSTART))
        assertFalse(DeviceState.requiredGranted(app))
        Prefs.setAutostartConfirmed(app, true)
        assertTrue(DeviceState.requiredGranted(app))
        assertTrue(DeviceState.permissionGranted(app, AppPermission.AUTOSTART))
        assertFalse(DeviceState.statusJson(app).has("autostart"))
        assertFalse(DeviceState.statusJson(app).has("autostart_confirmed"))
    }

    @Test
    fun masterOffAdmitsEntryButDoesNotChangeAnyActualOsSetting() {
        requireOnly(*AppPermission.values())
        Prefs.applyFeatureSettings(app, FeatureSettings(false))
        assertTrue(DeviceState.requiredGranted(app))
        assertFalse(DeviceState.fineLocation(app))
        assertFalse(DeviceState.notifications(app))
        assertFalse(DeviceState.locationEnabled(app))
        assertFalse(DeviceState.batteryUnrestricted(app))
    }
}

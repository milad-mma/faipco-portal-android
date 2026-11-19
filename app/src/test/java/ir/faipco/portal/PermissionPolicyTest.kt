package ir.faipco.portal

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class PermissionPolicyTest {
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        val protectedStore = ctx.getSharedPreferences("permission_policy_auth_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        setProtectedStore(protectedStore)
    }

    @After
    fun tearDown() = setProtectedStore(null)

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
    }

    private fun response(): JSONObject = JSONObject(
        """{"version_code":10001,"permission_policy":{"schema_version":1,"required":{
            "fine_location":false,"background_location":false,"location_enabled":false,
            "notifications":false,"battery_unrestricted":false,"autostart":false
        }}}""",
    )

    private fun apply(response: JSONObject) {
        Prefs.applyFeatureSettings(ctx, FeatureSettings(true, PermissionPolicy.fromLatestResponse(response)))
    }

    private fun rememberBackgroundRequirement() {
        val response = response()
        response.getJSONObject("permission_policy").getJSONObject("required").put("background_location", true)
        apply(response)
    }

    @Test
    fun currentBundledPolicyUsesIndependentBuildRequirementsAndTheirDependencies() {
        val policy = PermissionPolicy.current(ctx)
        assertEquals(BuildConfig.REQUIRE_FINE_LOCATION_ON_ENTRY || BuildConfig.REQUIRE_BACKGROUND_LOCATION_ON_ENTRY,
            policy.isRequired(AppPermission.FINE_LOCATION))
        assertEquals(BuildConfig.REQUIRE_BACKGROUND_LOCATION_ON_ENTRY, policy.isRequired(AppPermission.BACKGROUND_LOCATION))
        assertEquals(BuildConfig.REQUIRE_LOCATION_SERVICES_ON_ENTRY, policy.isRequired(AppPermission.LOCATION_ENABLED))
        assertEquals(BuildConfig.REQUIRE_NOTIFICATIONS_ON_ENTRY, policy.isRequired(AppPermission.NOTIFICATIONS))
        assertEquals(BuildConfig.REQUIRE_BATTERY_UNRESTRICTED_ON_ENTRY, policy.isRequired(AppPermission.BATTERY_UNRESTRICTED))
        assertEquals(BuildConfig.REQUIRE_AUTOSTART_ON_ENTRY, policy.isRequired(AppPermission.AUTOSTART))
    }

    @Test
    fun eachKnownBooleanControlsOnlyItsRequirement() {
        val response = response()
        response.getJSONObject("permission_policy").getJSONObject("required")
            .put("battery_unrestricted", true).put("autostart", true)
        apply(response)

        assertEquals(
            setOf(AppPermission.BATTERY_UNRESTRICTED, AppPermission.AUTOSTART),
            PermissionPolicy.current(ctx).required,
        )
        assertFalse(PermissionPolicy.current(ctx).isRequired(AppPermission.NOTIFICATIONS))
    }

    @Test
    fun backgroundRequirementAddsExplicitlyVisibleForegroundDependencyOnly() {
        rememberBackgroundRequirement()
        val policy = PermissionPolicy.current(ctx)
        assertEquals(setOf(AppPermission.FINE_LOCATION, AppPermission.BACKGROUND_LOCATION), policy.required)
        assertTrue(policy.isRequiredByDependency(AppPermission.FINE_LOCATION))
        assertFalse(policy.isRequiredByDependency(AppPermission.BACKGROUND_LOCATION))
        assertFalse(policy.isRequired(AppPermission.LOCATION_ENABLED))
    }

    @Test
    fun explicitlyRequiredForegroundIsNotLabelledAsAnInferredDependency() {
        val response = response()
        response.getJSONObject("permission_policy").getJSONObject("required")
            .put("fine_location", true).put("background_location", true)
        apply(response)
        assertFalse(PermissionPolicy.current(ctx).isRequiredByDependency(AppPermission.FINE_LOCATION))
    }

    @Test
    fun absentKnownFlagsUseBundledDefaultsRatherThanPreviousRemoteValues() {
        rememberBackgroundRequirement()
        apply(JSONObject("""{"permission_policy":{"schema_version":1,"required":{"fine_location":true}}}"""))
        val policy = PermissionPolicy.current(ctx)
        val expected = PermissionPolicy.of(PermissionPolicy.bundled().declaredRequired + AppPermission.FINE_LOCATION)
        assertEquals(expected, policy)
    }

    @Test
    fun legacyReleaseWithoutPolicyResetsRemoteRequirementsToBundledDefaults() {
        rememberBackgroundRequirement()
        apply(JSONObject("""{"version_code":10001,"version_name":"1.0.1"}"""))
        assertEquals(PermissionPolicy.bundled(), PermissionPolicy.current(ctx))
        assertFalse(ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).contains("permission_policy"))
    }

    @Test
    fun legacyNullReleaseRepresentedByEmptyResponseAlsoResetsToDefaults() {
        rememberBackgroundRequirement()
        // Api.request maps the legacy JSON null response to an empty JSONObject.
        apply(JSONObject())
        assertTrue(Prefs.featureEnabled(ctx))
        assertEquals(PermissionPolicy.bundled(), PermissionPolicy.current(ctx))
    }

    @Test
    fun malformedOrUnsupportedPoliciesPreserveTheLastValidatedSnapshot() {
        rememberBackgroundRequirement()
        val expected = PermissionPolicy.current(ctx)
        listOf(
            """{"permission_policy":null}""",
            """{"permission_policy":true}""",
            """{"permission_policy":{"schema_version":2,"required":{"notifications":false}}}""",
            """{"permission_policy":{"schema_version":"1","required":{}}}""",
            """{"permission_policy":{"schema_version":1,"required":[]}}""",
            """{"permission_policy":{"schema_version":1,"required":{"fine_location":"false"}}}""",
            """{"permission_policy":{"schema_version":1,"required":{"background_location":1}}}""",
            """{"permission_policy":{"schema_version":1,"required":{"notifications":null}}}""",
        ).forEach { raw ->
            apply(JSONObject(raw))
            assertEquals(raw, expected, PermissionPolicy.current(ctx))
        }
    }

    @Test
    fun invalidPolicyBeforeAnyValidRemoteConfigurationKeepsBundledDefaults() {
        apply(JSONObject("""{"permission_policy":{"schema_version":99,"required":{}}}"""))
        assertEquals(PermissionPolicy.bundled(), PermissionPolicy.current(ctx))
    }

    @Test
    fun unrelatedFutureFieldsCannotCreateExtraRequirements() {
        val response = response()
        response.getJSONObject("permission_policy").getJSONObject("required").put("future_permission", true)
        response.getJSONObject("permission_policy").put("future_setting", "anything")
        apply(response)
        assertEquals(emptySet<AppPermission>(), PermissionPolicy.current(ctx).required)
    }

    @Test
    fun failedFetchPreservesBothMasterSwitchAndCachedRequirements() = runBlocking {
        rememberBackgroundRequirement()
        val expected = PermissionPolicy.current(ctx)
        Work.applyFeatureSettings(ctx, null)
        assertTrue(Prefs.featureEnabled(ctx))
        assertEquals(expected, PermissionPolicy.current(ctx))
        Prefs.applyFeatureSettings(ctx, FeatureSettings(false))
        Work.applyFeatureSettings(ctx, null)
        assertFalse(Prefs.featureEnabled(ctx))
        assertEquals(PermissionPolicy.NONE, PermissionPolicy.current(ctx))
    }

    @Test
    fun masterOffOverridesEveryRequirementWithoutDestroyingTheCachedPolicy() {
        rememberBackgroundRequirement()
        val expected = PermissionPolicy.current(ctx)
        Prefs.applyFeatureSettings(ctx, FeatureSettings(false))
        assertEquals(PermissionPolicy.NONE, PermissionPolicy.current(ctx))
        assertTrue(DeviceState.requiredGranted(ctx))
        Prefs.applyFeatureSettings(ctx, FeatureSettings(true))
        assertEquals(expected, PermissionPolicy.current(ctx))
    }

    @Test
    fun policyCacheFromAnotherPortalOriginIsIgnored() {
        rememberBackgroundRequirement()
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit()
            .putString("permission_policy_origin", "https://different.example").commit()
        assertEquals(PermissionPolicy.bundled(), PermissionPolicy.current(ctx))
    }

    @Test
    fun corruptStoredPolicyCannotCrashEntryOrInventRequirements() {
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit()
            .putString("permission_policy_origin", BuildConfig.PORTAL_URL)
            .putString("permission_policy", "not-json").commit()
        assertEquals(PermissionPolicy.bundled(), PermissionPolicy.current(ctx))
    }

    @Test
    fun permissionOnlyUpdateLeavesCredentialsMonitoringGenerationConfigurationAndQueuesUntouched() {
        Prefs.setRegistration(ctx, "existing-device-token", 11L)
        val session = Prefs.session(ctx)!!
        val config = JSONObject().put("version", "same-fences").put("enabled", true)
        assertTrue(Prefs.setGeofenceConfig(ctx, config, session))
        val identity = Prefs.beginGeofenceRegistration(ctx, session)!!
        Prefs.setRegistered(ctx, "same-fences", 1, "platform")
        Prefs.enqueueEvent(ctx, JSONObject().put("id", "queued-before-policy"))

        rememberBackgroundRequirement()

        assertEquals(session, Prefs.session(ctx))
        assertEquals(identity, Prefs.geofenceIdentity(ctx))
        assertEquals("same-fences", Prefs.geofenceConfig(ctx)!!.getString("version"))
        assertEquals("same-fences", Prefs.registeredVersion(ctx))
        assertEquals("queued-before-policy", Prefs.queue(ctx, session).getJSONObject(0).getString("id"))
    }
}

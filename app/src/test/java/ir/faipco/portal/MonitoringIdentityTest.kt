package ir.faipco.portal

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.location.LocationManager
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class MonitoringIdentityTest {
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        val protectedStore = ctx.getSharedPreferences("faipco_monitoring_auth_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        // These tests exercise ownership independently of a device's Keystore provider.
        setProtectedStore(protectedStore)
    }

    @After
    fun tearDown() {
        setProtectedStore(null)
    }

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
    }

    private fun config(version: String = "site-config"): JSONObject = JSONObject()
        .put("version", version)
        .put("enabled", true)
        .put("online_tracking", true)
        .put("sites", JSONArray().put(JSONObject().put("id", 7)))

    private fun activate(token: String, deviceId: Long): Pair<DeviceSession, GeofenceIdentity> {
        Prefs.setRegistration(ctx, token, deviceId)
        val session = Prefs.session(ctx)!!
        assertTrue(Prefs.setGeofenceConfig(ctx, config(), session))
        return session to checkNotNull(Prefs.beginGeofenceRegistration(ctx, session))
    }

    private fun event(id: String): JSONObject = JSONObject().put("id", id).put("transition", "dwell")

    private fun ids(array: JSONArray): List<String> =
        (0 until array.length()).map { array.getJSONObject(it).getString("id") }

    private fun platformEvent(identity: GeofenceIdentity, siteId: Int = 7): Intent =
        Intent(ctx, GeofenceReceiver::class.java)
            .setAction("ir.faipco.portal.PROXIMITY.$siteId")
            .setData(Uri.parse("faipco-geofence://platform/${identity.deviceId}/${identity.generation}/$siteId"))
            .putExtra(GeofenceController.EXTRA_DEVICE_ID, identity.deviceId)
            .putExtra(GeofenceController.EXTRA_GENERATION, identity.generation)
            .putExtra(GeofenceController.EXTRA_ENGINE, "platform")
            .putExtra(GeofenceController.EXTRA_SITE_ID, siteId)
            .putExtra(LocationManager.KEY_PROXIMITY_ENTERING, true)

    @Test
    fun ownerSwitchInvalidatesMonitoringBeforeOldBroadcastCanMutateOrEnqueue() {
        val (a, oldIdentity) = activate("account-a", 11L)
        assertTrue(Prefs.withGeofenceIdentity(ctx, oldIdentity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.setInsideSinceElapsed(ctx, 100L)
            Prefs.setEnterElapsed(ctx, 7, 100L)
            Prefs.setInsideNotified(ctx, 7, true)
            Prefs.setLastOnlineElapsed(ctx, 110L)
            Prefs.setLastAliveElapsed(ctx, 120L)
            Prefs.enqueueEvent(ctx, event("already-queued-a"))
            Prefs.enqueueOnline(ctx, event("already-online-a"))
        })

        Prefs.setRegistration(ctx, "account-b", 22L)
        val b = Prefs.session(ctx)!!
        assertNull(Prefs.geofenceConfig(ctx))
        assertNull(Prefs.geofenceIdentity(ctx))
        assertTrue(Prefs.insideSites(ctx).isEmpty())
        assertEquals(-1L, Prefs.enterElapsed(ctx, 7))
        assertFalse(Prefs.insideNotified(ctx, 7))
        assertEquals(-1L, Prefs.insideSinceElapsed(ctx))
        assertEquals(-1L, Prefs.lastOnlineElapsed(ctx))
        assertEquals(-1L, Prefs.lastAliveElapsed(ctx))
        assertFalse(Prefs.withGeofenceIdentity(ctx, oldIdentity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.enqueueEvent(ctx, event("delayed-a"))
        })

        assertTrue(Prefs.insideSites(ctx).isEmpty())
        assertEquals(listOf("already-queued-a"), ids(Prefs.queue(ctx, a)))
        assertEquals(listOf("already-online-a"), ids(Prefs.onlineQueue(ctx, a)))
        assertEquals(0, Prefs.queue(ctx, b).length())
        assertEquals(0, Prefs.onlineQueue(ctx, b).length())
        assertEquals(1, Prefs.queue(ctx).length())
    }

    @Test
    fun sameOwnerTokenRotationPreservesMonitoringIdentityAndCurrentPresence() {
        val (_, identity) = activate("old-token", 11L)
        assertTrue(Prefs.withGeofenceIdentity(ctx, identity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.setInsideSinceElapsed(ctx, 100L)
            Prefs.setEnterElapsed(ctx, 7, 100L)
            Prefs.enqueueEvent(ctx, event("before-rotation"))
        })

        Prefs.setRegistration(ctx, "rotated-token", 11L)
        assertEquals(identity, Prefs.geofenceIdentity(ctx))
        assertEquals(setOf(7), Prefs.insideSites(ctx))
        assertEquals(100L, Prefs.enterElapsed(ctx, 7))
        assertEquals(100L, Prefs.insideSinceElapsed(ctx))
        assertNotNull(Prefs.geofenceConfig(ctx))
        assertTrue(Prefs.withGeofenceIdentity(ctx, identity) {
            Prefs.enqueueEvent(ctx, event("after-rotation"))
        })
        assertEquals(listOf("before-rotation", "after-rotation"), ids(Prefs.queue(ctx, Prefs.session(ctx)!!)))
    }

    @Test
    fun automaticOwnerSwitchInvalidatesOldMonitoringToo() {
        val (a, identity) = activate("account-a", 11L)
        Prefs.withGeofenceIdentity(ctx, identity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.setEnterElapsed(ctx, 7, 100L)
        }
        val pending = Prefs.beginLink(ctx)
        assertTrue(Prefs.completeLink(ctx, pending.id, a, "account-b", 22L))
        assertNull(Prefs.geofenceIdentity(ctx))
        assertNull(Prefs.geofenceConfig(ctx))
        assertTrue(Prefs.insideSites(ctx).isEmpty())
        assertEquals(-1L, Prefs.enterElapsed(ctx, 7))
        assertFalse(Prefs.withGeofenceIdentity(ctx, identity) {
            Prefs.enqueueEvent(ctx, event("delayed-a"))
        })
        assertEquals(0, Prefs.queue(ctx).length())
    }

    @Test
    fun replacingGeofenceGenerationRejectsDelayedBroadcastForSameOwner() {
        val (session, oldIdentity) = activate("account-a", 11L)
        val newIdentity = checkNotNull(Prefs.beginGeofenceRegistration(ctx, session))
        assertEquals(oldIdentity.deviceId, newIdentity.deviceId)
        assertNotEquals(oldIdentity.generation, newIdentity.generation)
        assertFalse(Prefs.withGeofenceIdentity(ctx, oldIdentity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.enqueueEvent(ctx, event("old-generation"))
        })
        assertTrue(Prefs.withGeofenceIdentity(ctx, newIdentity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.enqueueEvent(ctx, event("current-generation"))
        })
        assertEquals(listOf("current-generation"), ids(Prefs.queue(ctx, session)))
    }

    @Test
    fun legacyConfigWithoutAnOwnerIsNeverAssignedToCurrentAccount() {
        Prefs.setRegistration(ctx, "account-a", 11L)
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit()
            .putString("geofence_config", config("legacy").toString()).commit()
        assertNull(Prefs.geofenceConfig(ctx))
        assertNull(Prefs.beginGeofenceRegistration(ctx, Prefs.session(ctx)!!))
        assertNull(Prefs.geofenceIdentity(ctx))
    }

    @Test
    fun staleSyncCannotInstallConfigurationOrStartGenerationForNewAccount() {
        val (a, _) = activate("account-a", 11L)
        Prefs.setRegistration(ctx, "account-b", 22L)
        val b = Prefs.session(ctx)!!
        assertTrue(Prefs.setGeofenceConfig(ctx, config("b-config"), b))
        val bIdentity = checkNotNull(Prefs.beginGeofenceRegistration(ctx, b))
        assertFalse(Prefs.setGeofenceConfig(ctx, config("late-a-config"), a))
        assertNull(Prefs.beginGeofenceRegistration(ctx, a))
        assertEquals("b-config", Prefs.geofenceConfig(ctx)!!.getString("version"))
        assertEquals(bIdentity, Prefs.geofenceIdentity(ctx))
    }

    @Test
    fun staleClearCannotDeactivateNewOwnersMonitoringOrPresence() {
        val (a, _) = activate("account-a", 11L)
        val (_, bIdentity) = activate("account-b", 22L)
        Prefs.withGeofenceIdentity(ctx, bIdentity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.setEnterElapsed(ctx, 7, 200L)
        }
        assertNull(Prefs.deactivateGeofences(ctx, a))
        assertEquals(bIdentity, Prefs.geofenceIdentity(ctx))
        assertNotNull(Prefs.geofenceConfig(ctx))
        assertEquals(setOf(7), Prefs.insideSites(ctx))
        assertEquals(200L, Prefs.enterElapsed(ctx, 7))
    }

    @Test
    fun actualReceiverIgnoresDelayedPlatformIntentAfterAccountSwitch() {
        val (_, aIdentity) = activate("account-a", 11L)
        val oldIntent = platformEvent(aIdentity)
        val (_, bIdentity) = activate("account-b", 22L)

        GeofenceReceiver().onReceive(ctx, oldIntent)

        assertEquals(bIdentity, Prefs.geofenceIdentity(ctx))
        assertTrue(Prefs.insideSites(ctx).isEmpty())
        assertEquals(-1L, Prefs.enterElapsed(ctx, 7))
        assertEquals(0, Prefs.queue(ctx).length())
        assertEquals(0, Prefs.onlineQueue(ctx).length())
        assertEquals(0, Prefs.diagQueue(ctx).length())
    }

    @Test
    fun actualReceiverIgnoresDelayedPlatformIntentFromPreviousGeneration() {
        val (session, oldIdentity) = activate("account-a", 11L)
        val oldIntent = platformEvent(oldIdentity)
        val current = checkNotNull(Prefs.beginGeofenceRegistration(ctx, session))

        GeofenceReceiver().onReceive(ctx, oldIntent)

        assertEquals(current, Prefs.geofenceIdentity(ctx))
        assertTrue(Prefs.insideSites(ctx).isEmpty())
        assertEquals(0, Prefs.queue(ctx).length())
        assertEquals(0, Prefs.onlineQueue(ctx).length())
        assertEquals(0, Prefs.diagQueue(ctx).length())
    }

    @Test
    fun intentIdentityRejectsDisagreementBetweenUriAndExtras() {
        val identity = GeofenceIdentity(11L, "generation-a")
        val valid = platformEvent(identity)
        assertEquals(identity, GeofenceController.identity(valid))
        assertNull(GeofenceController.identity(Intent(valid).putExtra(GeofenceController.EXTRA_DEVICE_ID, 22L)))
        assertNull(GeofenceController.identity(Intent(valid).putExtra(GeofenceController.EXTRA_GENERATION, "generation-b")))
        assertNull(GeofenceController.identity(Intent(valid).putExtra(GeofenceController.EXTRA_ENGINE, "gms")))
        assertNull(GeofenceController.identity(Intent(valid).putExtra(GeofenceController.EXTRA_SITE_ID, 8)))
        assertNull(GeofenceController.identity(Intent(valid).setData(Uri.parse("faipco-geofence://unexpected/11/generation-a/7"))))
    }

    @Test
    fun onlineRecordDoesNotAdoptOldPresenceWithoutMatchingCurrentConfiguration() {
        val (_, oldIdentity) = activate("account-a", 11L)
        Prefs.withGeofenceIdentity(ctx, oldIdentity) {
            Prefs.setInsideSites(ctx, setOf(7))
            Prefs.setInsideSinceElapsed(ctx, Clock.elapsed())
        }
        Prefs.setRegistration(ctx, "account-b", 22L)
        // Even stale legacy fields on disk cannot substitute for a scoped active identity.
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit()
            .putString("inside_sites", "7")
            .putLong("inside_since_elapsed", Clock.elapsed()).commit()

        Online.record(ctx, "online")
        Online.record(ctx, "alive")

        assertNull(Prefs.geofenceConfig(ctx))
        assertNull(Prefs.geofenceIdentity(ctx))
        assertEquals(0, Prefs.onlineQueue(ctx).length())
        assertEquals(-1L, Prefs.lastOnlineElapsed(ctx))
        assertEquals(-1L, Prefs.lastAliveElapsed(ctx))
    }

    @Test
    fun receiverMutationAndEnqueueAreAtomicWithAccountSwitch() {
        val (a, identity) = activate("account-a", 11L)
        val insideGuard = CountDownLatch(1)
        val releaseReceiver = CountDownLatch(1)
        val switchAttempted = CountDownLatch(1)
        val switchFinished = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val receiver = workers.submit<Boolean> {
                Prefs.withGeofenceIdentity(ctx, identity) {
                    insideGuard.countDown()
                    check(releaseReceiver.await(5, TimeUnit.SECONDS))
                    Prefs.setInsideSites(ctx, setOf(7))
                    Prefs.enqueueEvent(ctx, event("a-before-switch"))
                }
            }
            assertTrue(insideGuard.await(5, TimeUnit.SECONDS))
            val switching = workers.submit {
                switchAttempted.countDown()
                Prefs.setRegistration(ctx, "account-b", 22L)
                switchFinished.countDown()
            }
            assertTrue(switchAttempted.await(5, TimeUnit.SECONDS))
            // A validated receiver must keep its ownership until its event has been queued.
            assertFalse(switchFinished.await(150, TimeUnit.MILLISECONDS))
            releaseReceiver.countDown()
            assertTrue(receiver.get(5, TimeUnit.SECONDS))
            switching.get(5, TimeUnit.SECONDS)

            assertEquals(DeviceSession("account-b", 22L), Prefs.session(ctx))
            assertEquals(listOf("a-before-switch"), ids(Prefs.queue(ctx, a)))
            assertEquals(0, Prefs.queue(ctx, Prefs.session(ctx)!!).length())
            assertTrue(Prefs.insideSites(ctx).isEmpty())
        } finally {
            releaseReceiver.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun gmsRequestIdsCarryOwnerAndGenerationAndRejectUnscopedOrForeignEvents() {
        val a = GeofenceIdentity(11L, "generation-a")
        val next = GeofenceIdentity(11L, "generation-b")
        val b = GeofenceIdentity(22L, "generation-a")
        val requestId = a.requestId(7)
        assertEquals(7, a.siteId(requestId))
        assertNull(next.siteId(requestId))
        assertNull(b.siteId(requestId))
        assertNull(a.siteId("7"))
        assertNull(a.siteId(""))
        assertNull(a.siteId(requestId + "garbage"))
        assertNotEquals(requestId, a.requestId(8))
    }
}

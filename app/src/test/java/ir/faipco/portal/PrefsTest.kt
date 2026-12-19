package ir.faipco.portal

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class PrefsTest {
    private lateinit var ctx: Context
    private lateinit var protectedStore: SharedPreferences

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        protectedStore = ctx.getSharedPreferences("faipco_auth_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        // Test authentication state independently of a real device's Android Keystore provider.
        setProtectedStore(protectedStore)
    }

    @Test fun offlineClickIsRetriedOnceForItsOwnRegistration() {
        Prefs.setRegistration(ctx, "first", 310L)
        assertTrue(NotificationClicks.save(ctx, 310L, 12500L))
        assertTrue(NotificationClicks.save(ctx, 310L, 12500L))
        assertFalse(NotificationClicks.send(ctx, 310L, 12500L) { _, _ -> throw IOException() })
        assertEquals(listOf(12500L), NotificationClicks.pending(ctx, 310L))
        Prefs.setRegistration(ctx, "second", 311L)
        NotificationClicks.send(ctx, 310L, 12500L) { _, _ -> error("wrong account") }
        assertTrue(NotificationClicks.pending(ctx, 311L).isEmpty())
        assertEquals(listOf(12500L), NotificationClicks.pending(ctx, 310L))
        Prefs.setRegistration(ctx, "first", 310L)
        assertFalse(NotificationClicks.send(ctx, 310L, 12500L) { _, _ -> false })
        assertTrue(NotificationClicks.send(ctx, 310L, 12500L) { token, id ->
            token == "first" && id == 12500L
        })
        assertTrue(NotificationClicks.pending(ctx, 310L).isEmpty())
        NotificationClicks.send(ctx, 310L, 12500L) { _, _ -> error("duplicate") }
    }

    @After
    fun tearDown() {
        setProtectedStore(null)
    }

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
    }

    private fun event(id: String): JSONObject = JSONObject().put("id", id).put("transition", "enter")

    private fun ids(array: JSONArray): List<String> =
        (0 until array.length()).map { array.getJSONObject(it).getString("id") }

    @Test
    fun completedAttemptStoresCredentialAndConsumesOnlyItsNonce() {
        val pending = Prefs.beginLink(ctx)
        assertEquals(pending, Prefs.pendingLink(ctx))
        assertTrue(pending.nonce.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertTrue(Prefs.completeLink(ctx, pending.id, null, "issued-token", 11L))
        assertEquals(DeviceSession("issued-token", 11L), Prefs.session(ctx))
        assertNull(Prefs.pendingLink(ctx))
        assertEquals("issued-token", protectedStore.getString("device_token", null))
        assertEquals(11L, protectedStore.getLong("device_id", 0L))
        assertFalse(protectedStore.contains("link_nonce"))
        assertFalse(protectedStore.contains("link_id"))
    }

    @Test
    fun delayedIssuedResponseIsSavedWhileNewerAttemptRemainsAndCanComplete() {
        Prefs.setRegistration(ctx, "current-token", 11L)
        val older = Prefs.beginLink(ctx)
        val requestStarted = CountDownLatch(1)
        val responseAvailable = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            // Match the registration boundary: snapshot before HTTP, save its one-use
            // response after another browser launch has replaced only the pending nonce.
            val completion = worker.submit<Boolean> {
                val beforeHttp = Prefs.session(ctx)
                requestStarted.countDown()
                check(responseAvailable.await(5, TimeUnit.SECONDS))
                Prefs.completeLink(ctx, older.id, beforeHttp, "issued-a", 12L)
            }
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            val newer = Prefs.beginLink(ctx)
            assertNotEquals(older.id, newer.id)
            assertNotEquals(older.nonce, newer.nonce)
            responseAvailable.countDown()
            assertTrue(completion.get(5, TimeUnit.SECONDS))
            assertEquals(DeviceSession("issued-a", 12L), Prefs.session(ctx))
            assertEquals("issued-a", protectedStore.getString("device_token", null))
            assertEquals(newer, Prefs.pendingLink(ctx))
            assertFalse(Prefs.discardLink(ctx, older.id))

            val beforeNewRequest = Prefs.session(ctx)
            assertTrue(Prefs.completeLink(ctx, newer.id, beforeNewRequest, "issued-b", 22L))
            assertEquals(DeviceSession("issued-b", 22L), Prefs.session(ctx))
            assertNull(Prefs.pendingLink(ctx))
        } finally {
            responseAvailable.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun manualRegistrationInvalidatesAutomaticAttempt() {
        val old = Prefs.beginLink(ctx)
        val beforeHttp = Prefs.session(ctx)
        Prefs.setRegistration(ctx, "manual-token", 21L)
        assertNull(Prefs.pendingLink(ctx))
        assertFalse(Prefs.completeLink(ctx, old.id, beforeHttp, "late-token", 22L))
        assertEquals(DeviceSession("manual-token", 21L), Prefs.session(ctx))
    }

    @Test
    fun staleResponseCannotOverwriteRotatedCredentialOrConsumeNewPendingAttempt() {
        Prefs.setRegistration(ctx, "old-token", 11L)
        val old = Prefs.beginLink(ctx)
        val beforeHttp = Prefs.session(ctx)
        Prefs.setRegistration(ctx, "new-token", 11L)
        val newer = Prefs.beginLink(ctx)
        assertFalse(Prefs.completeLink(ctx, old.id, beforeHttp, "stale-issued-token", 11L))
        assertEquals(DeviceSession("new-token", 11L), Prefs.session(ctx))
        assertEquals(newer, Prefs.pendingLink(ctx))
        assertFalse(Prefs.discardLink(ctx, old.id))
    }

    @Test
    fun completedRequestStillSavesIssuedCredentialAfterItsPendingAttemptExpires() {
        val pending = Prefs.beginLink(ctx)
        val beforeHttp = Prefs.session(ctx)
        assertTrue(Prefs.discardLink(ctx, pending.id))
        assertTrue(Prefs.completeLink(ctx, pending.id, beforeHttp, "issued-token", 11L))
        assertEquals(DeviceSession("issued-token", 11L), Prefs.session(ctx))
        assertNull(Prefs.pendingLink(ctx))
    }

    @Test
    fun oldUnauthorizedResponseCannotClearNewToken() {
        Prefs.setRegistration(ctx, "old-token", 11L)
        Prefs.setRegistration(ctx, "new-token", 11L)
        assertFalse(Prefs.clearSessionIfToken(ctx, "old-token"))
        assertEquals(DeviceSession("new-token", 11L), Prefs.session(ctx))
        assertTrue(Prefs.clearSessionIfToken(ctx, "new-token"))
        assertNull(Prefs.session(ctx))
        assertEquals(11L, protectedStore.getLong("device_id", 0L))
    }

    @Test
    fun revokedSessionsDoNotAttributeNewEventsToRetainedOwnerId() {
        Prefs.setRegistration(ctx, "first-token", 11L)
        Prefs.enqueueEvent(ctx, event("before-revoke"))
        assertTrue(Prefs.clearSessionIfToken(ctx, "first-token"))
        Prefs.enqueueEvent(ctx, event("while-unlinked"))
        Prefs.setRegistration(ctx, "next-token", 11L)
        assertEquals(listOf("before-revoke"), ids(Prefs.queue(ctx, Prefs.session(ctx)!!)))
        assertEquals(2, Prefs.queue(ctx).length())
    }

    @Test
    fun sameOwnerTokenRotationPreservesQueueAndStripsLocalMetadata() {
        Prefs.setRegistration(ctx, "old-token", 11L)
        val input = event("queued-event")
        Prefs.enqueueEvent(ctx, input)
        assertFalse(input.has("_faipco_device_id"))
        Prefs.setRegistration(ctx, "new-token", 11L)
        val sendable = Prefs.queue(ctx, Prefs.session(ctx)!!)
        assertEquals(listOf("queued-event"), ids(sendable))
        assertFalse(sendable.getJSONObject(0).has("_faipco_device_id"))
        assertEquals(11L, Prefs.queue(ctx).getJSONObject(0).getLong("_faipco_device_id"))
    }

    @Test
    fun otherAccountQueuesAreRetainedAndNeverIncludedInNewAccountPayloads() {
        Prefs.setRegistration(ctx, "account-a", 11L)
        Prefs.enqueueEvent(ctx, event("a-attendance"))
        Prefs.enqueueOnline(ctx, event("a-online"))
        Prefs.enqueueDiag(ctx, event("a-diagnostic"))
        Prefs.setRegistration(ctx, "account-b", 22L)
        Prefs.enqueueEvent(ctx, event("b-attendance"))
        Prefs.enqueueOnline(ctx, event("b-online"))
        Prefs.enqueueDiag(ctx, event("b-diagnostic"))
        val b = Prefs.session(ctx)!!
        assertEquals(listOf("b-attendance"), ids(Prefs.queue(ctx, b)))
        assertEquals(listOf("b-online"), ids(Prefs.onlineQueue(ctx, b)))
        assertEquals(listOf("b-diagnostic"), ids(Prefs.diagQueue(ctx, b)))
        assertEquals(2, Prefs.queue(ctx).length())
        assertEquals(2, Prefs.onlineQueue(ctx).length())
        assertEquals(2, Prefs.diagQueue(ctx).length())
        Prefs.removeEvents(ctx, setOf("b-attendance"))
        assertEquals(listOf("a-attendance"), ids(Prefs.queue(ctx)))
    }

    @Test
    fun legacyUnownedEventsAreNotAssignedToTheNextRegistration() {
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit()
            .putString("event_queue", JSONArray().put(event("legacy")).toString()).commit()
        Prefs.enqueueEvent(ctx, event("no-session"))
        Prefs.setRegistration(ctx, "new-account", 22L)
        Prefs.enqueueEvent(ctx, event("new-owned"))
        assertEquals(listOf("new-owned"), ids(Prefs.queue(ctx, Prefs.session(ctx)!!)))
        assertEquals(listOf("legacy", "no-session", "new-owned"), ids(Prefs.queue(ctx)))
        assertEquals(0, Prefs.queue(ctx, DeviceSession("legacy-token", null)).length())
        assertEquals(2, Prefs.heldEventCount(ctx, Prefs.session(ctx)))
        assertEquals(3, Prefs.heldEventCount(ctx, null))
    }

    @Test
    fun callerCannotSupplyAnotherOwnersQueueTag() {
        Prefs.setRegistration(ctx, "account-a", 11L)
        Prefs.enqueueEvent(ctx, event("spoofed").put("_faipco_device_id", 22L))
        assertEquals(listOf("spoofed"), ids(Prefs.queue(ctx, Prefs.session(ctx)!!)))
        assertEquals(0, Prefs.queue(ctx, DeviceSession("account-b", 22L)).length())
    }

    @Test
    fun newAccountEventsDoNotEvictQuarantinedRecordsAtOldCapacity() {
        Prefs.enqueueEvent(ctx, event("quarantined"))
        Prefs.setRegistration(ctx, "account-a", 11L)
        repeat(201) { Prefs.enqueueEvent(ctx, event("a-$it")) }
        assertEquals(202, Prefs.queue(ctx).length())
        assertEquals("quarantined", Prefs.queue(ctx).getJSONObject(0).getString("id"))
        assertEquals(201, Prefs.queue(ctx, Prefs.session(ctx)!!).length())
    }

    @Test
    fun diagnosticQueueKeepsItsExistingRetentionLimit() {
        Prefs.setRegistration(ctx, "account-a", 11L)
        repeat(51) { Prefs.enqueueDiag(ctx, event("diag-$it")) }
        assertEquals(50, Prefs.diagQueue(ctx).length())
        assertEquals("diag-1", Prefs.diagQueue(ctx).getJSONObject(0).getString("id"))
    }

    @Test
    fun initialConcurrentRequestsUseTheSameInstallationId() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (1..20).map { pool.submit<String> { Prefs.deviceUid(ctx) } }
            val values = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, values.toSet().size)
            assertEquals(values[0], ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).getString("device_uid", null))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun failedDurableWriteIsReportedInsteadOfClaimingSuccessfulConnection() {
        val pending = Prefs.beginLink(ctx)
        val failing = object : SharedPreferences by protectedStore {
            override fun edit(): SharedPreferences.Editor {
                return object : SharedPreferences.Editor {
                    override fun putString(key: String?, value: String?): SharedPreferences.Editor = this
                    override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
                    override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
                    override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
                    override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
                    override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
                    override fun remove(key: String?): SharedPreferences.Editor = this
                    override fun clear(): SharedPreferences.Editor = this
                    override fun commit(): Boolean = false
                    override fun apply() = Unit
                }
            }
        }
        setProtectedStore(failing)
        try {
            Prefs.beginLink(ctx)
            fail("A failed durable write must throw IOException")
        } catch (_: IOException) {
            // Expected: a nonce must not be delivered before it is safely stored.
        }
        try {
            Prefs.completeLink(ctx, pending.id, null, "issued-token", 11L)
            fail("A failed credential commit must throw IOException")
        } catch (_: IOException) {
            // A received one-use credential is not reported as durably saved.
        }
        assertNull(Prefs.session(ctx))
        assertEquals(pending, Prefs.pendingLink(ctx))
    }

    @Test
    fun recoverOnlyServerVerifiedPreviousEvents() {
        Prefs.enqueueEvent(ctx, event("legacy"))
        Prefs.setRegistration(ctx, "first", 11L)
        Prefs.enqueueEvent(ctx, event("same"))
        Prefs.setRegistration(ctx, "other", 22L)
        Prefs.enqueueEvent(ctx, event("other"))
        Prefs.setRegistration(ctx, "new", 33L)
        val owners = JSONArray().put(11L)
        assertFalse(Prefs.reclaimEvents(ctx, "first", owners))
        assertTrue(Prefs.reclaimEvents(ctx, "new", owners))
        assertFalse(Prefs.reclaimEvents(ctx, "new", owners))
        assertEquals(listOf("same"), ids(Prefs.queue(ctx, Prefs.session(ctx)!!)))
        Prefs.removeEvents(ctx, setOf("same", "other", "legacy"))
        assertEquals(listOf("legacy", "other"), ids(Prefs.queue(ctx)))
    }
}

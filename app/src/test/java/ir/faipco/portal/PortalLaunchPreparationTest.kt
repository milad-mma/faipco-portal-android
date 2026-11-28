package ir.faipco.portal

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class PortalLaunchPreparationTest {
    private lateinit var ctx: Context
    private lateinit var protectedStore: SharedPreferences
    // Follow the active variant, just like PortalLaunchPreparation.
    private val portal = BuildConfig.PORTAL_URL

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        protectedStore = ctx.getSharedPreferences("faipco_launch_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        setProtectedStore(protectedStore)
    }

    @After
    fun tearDown() = setProtectedStore(null)

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
    }

    private fun failOnProtectedAccess(): SharedPreferences = object : SharedPreferences by protectedStore {
        override fun getString(key: String?, defValue: String?): String? = error("Protected read while OFF: $key")
        override fun getLong(key: String?, defValue: Long): Long = error("Protected read while OFF: $key")
        override fun edit(): SharedPreferences.Editor = error("Protected write while OFF")
    }

    private fun browser(action: (String) -> Unit): suspend (String, () -> Unit) -> Unit = { url, acknowledged ->
        action(url)
        acknowledged()
    }

    @Test
    fun disabledLaunchAndNativeWorkGuardsNeverReadProtectedCredentials() = runBlocking {
        val previous = Prefs.beginLink(ctx)
        Prefs.setFeatureEnabled(ctx, false)
        setProtectedStore(failOnProtectedAccess())
        val urls = mutableListOf<String>()
        PortalLaunchPreparation.launch(
            ctx, "$portal/profile#link=caller", { true }, browser { urls += it },
            { fail("OFF launch scheduled registration") }, { throw AssertionError(it) },
        )
        assertEquals(listOf("$portal/profile?source=android-app"), urls)
        assertNull(Work.activeSession(ctx))
        assertEquals(DeviceRegistration.LinkResult.FINISHED, DeviceRegistration.automatic(ctx, previous.id))
        Work.resumeLinking(ctx)
        Work.startLinking(ctx, previous.id)
        Work.syncNow(ctx, forceRegister = true)
        Work.reportStatusSoon(ctx)
        Work.uploadNow(ctx)
        Work.uploadOnlineNow(ctx)
        Work.uploadDiagNow(ctx)
        // Disabling does not erase a previous attempt or user-owned queued data.
        assertEquals(previous.id, protectedStore.getString("link_id", null))
        assertEquals(previous.nonce, protectedStore.getString("link_nonce", null))
    }

    @Test
    fun enabledLaunchCommitsOffCallerThreadBeforeHandingFreshNonceToBrowser() = runBlocking {
        Prefs.setRegistration(ctx, "existing-token", 11L)
        val callerThread = Thread.currentThread()
        val writerThread = AtomicReference<Thread>()
        setProtectedStore(object : SharedPreferences by protectedStore {
            override fun edit(): SharedPreferences.Editor {
                val actual = protectedStore.edit()
                return object : SharedPreferences.Editor by actual {
                    override fun commit(): Boolean {
                        writerThread.set(Thread.currentThread())
                        return actual.commit()
                    }
                    override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                        actual.putString(key, value)
                        return this
                    }
                    override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                        actual.putLong(key, value)
                        return this
                    }
                    override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                        actual.putInt(key, value)
                        return this
                    }
                    override fun remove(key: String?): SharedPreferences.Editor {
                        actual.remove(key)
                        return this
                    }
                }
            }
        })
        val nonces = mutableListOf<String>()
        val scheduled = mutableListOf<String>()
        repeat(2) {
            PortalLaunchPreparation.launch(ctx, portal, { true }, browser { url ->
                assertSame(callerThread, Thread.currentThread())
                assertNotSame(callerThread, writerThread.get())
                val durableNonce = protectedStore.getString("link_nonce", null)!!
                nonces += durableNonce
                assertEquals("$portal/?source=android-app#link=$durableNonce&installation=${Prefs.deviceUid(ctx)}", url)
                assertEquals("existing-token", protectedStore.getString("device_token", null))
            }, { id ->
                assertEquals(protectedStore.getString("link_id", null), id)
                scheduled += id
            }, { throw AssertionError(it) })
        }
        assertEquals(2, scheduled.distinct().size)
        assertEquals(2, nonces.distinct().size)
    }

    @Test
    fun simultaneousRealLaunchesWaitForActualBrowserAcknowledgementBeforeReplacingNonce() = runBlocking {
        val firstReady = CountDownLatch(1)
        val releaseFirst = CompletableDeferred<Unit>()
        val acknowledgeFirst = AtomicReference<() -> Unit>()
        val secondStarted = CountDownLatch(1)
        val secondPrepared = CountDownLatch(1)
        val urls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val first = launch(Dispatchers.Default) {
            PortalLaunchPreparation.launch(ctx, "$portal/first", { true }, { url, acknowledged ->
                // ABH launchTwa() may return now, before Chrome connects or its splash
                // is ready. Only the completion below is an actual browser handoff.
                acknowledgeFirst.set {
                    assertTrue(url.endsWith("#link=${protectedStore.getString("link_nonce", null)}&installation=${Prefs.deviceUid(ctx)}"))
                    urls += url
                    acknowledged()
                    releaseFirst.complete(Unit)
                }
                firstReady.countDown()
                releaseFirst.await()
            }, {}, { throw AssertionError(it) })
        }
        var second: kotlinx.coroutines.Job? = null
        try {
            assertTrue(firstReady.await(5, TimeUnit.SECONDS))
            second = launch(Dispatchers.Default) {
                secondStarted.countDown()
                PortalLaunchPreparation.launch(ctx, "$portal/second", { true }, browser { url ->
                    assertTrue(url.endsWith("#link=${protectedStore.getString("link_nonce", null)}&installation=${Prefs.deviceUid(ctx)}"))
                    urls += url
                }, {}, { throw AssertionError(it) }, { secondPrepared.countDown() })
            }
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
            assertFalse("Second launch replaced the first nonce before its handoff", secondPrepared.await(150, TimeUnit.MILLISECONDS))
        } finally {
            acknowledgeFirst.get()?.invoke()
        }
        joinAll(first, second!!)
        assertEquals(2, urls.size)
        assertTrue(urls[0].startsWith("$portal/first?"))
        assertTrue(urls[1].startsWith("$portal/second?"))
        assertNotEquals(urls[0].substringAfter("#link="), urls[1].substringAfter("#link="))
    }

    @Test
    fun acknowledgedBrowserNonceAndScheduledWorkSurviveCancellationBeforeAwaitResumes() = runBlocking {
        Prefs.setRegistration(ctx, "keep-token", 11L)
        val ready = CountDownLatch(1)
        val acknowledge = AtomicReference<() -> Unit>()
        val scheduled = AtomicReference<String>()
        val job = launch(Dispatchers.Default) {
            PortalLaunchPreparation.launch(ctx, portal, { true }, { _, delivered ->
                acknowledge.set(delivered)
                ready.countDown()
                // Simulate cancellation winning before the suspended caller resumes,
                // although Android has already launched the browser and called back.
                awaitCancellation()
            }, { scheduled.set(it) }, { throw AssertionError(it) })
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        val pending = Prefs.pendingLink(ctx)!!
        acknowledge.get().invoke()
        job.cancelAndJoin()
        assertEquals(pending.id, scheduled.get())
        assertEquals(pending, Prefs.pendingLink(ctx))
        assertEquals(DeviceSession("keep-token", 11L), Prefs.session(ctx))
    }

    @Test
    fun unacknowledgedBrowserIsClosedBeforeCancellationLetsNextLaunchPrepare() = runBlocking {
        val ready = CountDownLatch(1)
        val closed = AtomicBoolean(false)
        val first = launch(Dispatchers.Default) {
            PortalLaunchPreparation.launch(ctx, portal, { true }, { _, _ ->
                ready.countDown()
                try {
                    awaitCancellation()
                } finally {
                    // MainLauncherActivity destroys its pending TwaLauncher here.
                    closed.set(true)
                }
            }, { fail("Unacknowledged browser was scheduled") }, { throw AssertionError(it) })
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        val firstId = Prefs.pendingLink(ctx)!!.id
        val second = launch(Dispatchers.Default) {
            PortalLaunchPreparation.launch(ctx, "$portal/second", { true }, browser {}, {},
                { throw AssertionError(it) }, {
                    assertTrue(closed.get())
                    assertNotEquals(firstId, Prefs.pendingLink(ctx)?.id)
                })
        }
        first.cancelAndJoin()
        second.join()
        assertTrue(closed.get())
        assertNotEquals(firstId, Prefs.pendingLink(ctx)!!.id)
    }

    @Test
    fun destroyedActivityDiscardsOnlyItsUnlaunchedAttemptAndNeverOpensBrowser() = runBlocking {
        var newer: PendingLink? = null
        PortalLaunchPreparation.launch(ctx, portal, {
            newer = Prefs.beginLink(ctx)
            false
        }, browser { fail("Destroyed Activity launched a browser") }, { fail("Unlaunched attempt was scheduled") },
            { throw AssertionError(it) })
        assertNotNull(newer)
        assertEquals(newer, Prefs.pendingLink(ctx))
    }

    @Test
    fun cancellationAfterCommitCleansUnlaunchedNonceWithoutErasingWorkingSession() = runBlocking {
        Prefs.setRegistration(ctx, "keep-token", 11L)
        val committed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        setProtectedStore(interceptCommits { actual ->
            val result = actual.commit()
            if (first.compareAndSet(true, false)) {
                committed.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            result
        })
        val job = launch(Dispatchers.Default) {
            PortalLaunchPreparation.launch(ctx, portal, { true }, browser { fail("Cancelled launch opened browser") },
                { fail("Cancelled launch scheduled registration") }, { throw AssertionError(it) })
        }
        try {
            assertTrue(committed.await(5, TimeUnit.SECONDS))
            job.cancel()
        } finally {
            release.countDown()
        }
        job.cancelAndJoin()
        assertNull(Prefs.pendingLink(ctx))
        assertEquals(DeviceSession("keep-token", 11L), Prefs.session(ctx))
    }

    @Test
    fun featureTurningOffDuringCommitRemovesAttemptAndOpensSanitizedPortal() = runBlocking {
        val first = AtomicBoolean(true)
        setProtectedStore(interceptCommits { actual ->
            actual.commit().also {
                if (first.compareAndSet(true, false)) Prefs.setFeatureEnabled(ctx, false)
            }
        })
        val urls = mutableListOf<String>()
        PortalLaunchPreparation.launch(ctx, "$portal/profile#link=caller", { true }, browser { urls += it },
            { fail("Disabled attempt was scheduled") }, { throw AssertionError(it) })
        assertEquals(listOf("$portal/profile?source=android-app"), urls)
        assertNull(Prefs.pendingLink(ctx))
    }

    @Test
    fun durableWriteFailureStillOpensUnlinkedPortalAndRetainsExistingCredential() = runBlocking {
        Prefs.setRegistration(ctx, "keep-token", 11L)
        setProtectedStore(interceptCommits { false })
        val errors = mutableListOf<Exception>()
        val urls = mutableListOf<String>()
        PortalLaunchPreparation.launch(ctx, "$portal/profile#link=caller", { true }, browser { urls += it },
            { fail("Failed durable attempt was scheduled") }, errors::add)
        assertEquals(listOf("$portal/profile?source=android-app"), urls)
        assertEquals(1, errors.size)
        assertTrue(errors.single() is IOException)
        assertEquals(DeviceSession("keep-token", 11L), Prefs.session(ctx))
        assertNull(Prefs.pendingLink(ctx))
    }

    /** Keep fluent editor calls on the wrapper so the test controls the actual commit boundary. */
    private fun interceptCommits(commit: (SharedPreferences.Editor) -> Boolean): SharedPreferences =
        object : SharedPreferences by protectedStore {
            override fun edit(): SharedPreferences.Editor {
                val actual = protectedStore.edit()
                return object : SharedPreferences.Editor by actual {
                    override fun commit(): Boolean = commit(actual)
                    override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                        actual.putString(key, value)
                        return this
                    }
                    override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                        actual.putLong(key, value)
                        return this
                    }
                    override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                        actual.putInt(key, value)
                        return this
                    }
                    override fun remove(key: String?): SharedPreferences.Editor {
                        actual.remove(key)
                        return this
                    }
                }
            }
        }
}

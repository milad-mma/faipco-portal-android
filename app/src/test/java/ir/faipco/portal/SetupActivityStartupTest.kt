package ir.faipco.portal

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Real Activity and permission flow; no portal requests, real credentials or browser launch. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class SetupActivityStartupTest {
    private lateinit var app: Application
    private lateinit var protectedStore: SharedPreferences
    private lateinit var featureCache: FeatureRefreshCache
    private val protectedAccesses = ConcurrentLinkedQueue<String>()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        protectedStore = app.getSharedPreferences("faipco_setup_startup_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        featureCache = Work::class.java.getDeclaredField("featureRefreshCache")
            .apply { isAccessible = true }.get(null) as FeatureRefreshCache
        featureCache.invalidate()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
    }

    @After
    fun tearDown() {
        setProtectedStore(null)
        featureCache.invalidate()
    }

    @Test
    fun cachedMasterOffRendersAndOpensPortalWithoutAnyProtectedAccess() {
        cacheFeature(false)
        setProtectedStore(observeProtectedStore())
        val controller = Robolectric.buildActivity(SetupActivity::class.java)
            .create().start().resume()
        val activity = controller.get()
        val lifecycleJob = activity.lifecycleScope.coroutineContext[Job]!!
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(visibleText(activity.window.decorView).contains("پرتال آمادهٔ استفاده است"))
            val action = activity.findViewById<AppCompatButton>(R.id.setup_primary_action)
            assertTrue(action.isEnabled)
            assertTrue(action.performClick())
            assertEquals(
                MainLauncherActivity::class.java.name,
                shadowOf(activity).nextStartedActivity.component?.className,
            )
            assertTrue(activity.isFinishing)
        } finally {
            controller.pause().stop().destroy()
            await { lifecycleJob.isCompleted }
        }
        assertTrue("OFF setup touched protected state: $protectedAccesses", protectedAccesses.isEmpty())
    }

    @Test
    fun onboardingCanRequestPermissionAndContinueWhileProtectedReadIsStillRunning() {
        cacheFeature(true)
        val readStarted = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val firstRead = AtomicBoolean(true)
        setProtectedStore(observeProtectedStore {
            if (firstRead.compareAndSet(true, false)) {
                readStarted.countDown()
                check(releaseRead.await(5, TimeUnit.SECONDS)) { "Test did not release the background read" }
            }
        })
        val intent = Intent(app, SetupActivity::class.java)
            .putExtra(SetupActivity.EXTRA_ONBOARDING, true)
        val controller = Robolectric.buildActivity(SetupActivity::class.java, intent)
            .create().start().resume()
        val activity = controller.get()
        val lifecycleJob = activity.lifecycleScope.coroutineContext[Job]!!
        try {
            await { readStarted.count == 0L }
            val action = activity.findViewById<AppCompatButton>(R.id.setup_primary_action)
            assertEquals("فعال‌کردن اعلان‌های پرتال", action.text.toString())
            assertFalse(activity.isFinishing)
            assertTrue(action.performClick())

            val request = shadowOf(activity).lastRequestedPermission
            assertNotNull(request)
            assertArrayEquals(arrayOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions)
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
            activity.onRequestPermissionsResult(
                request.requestCode, request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED),
            )

            assertTrue("Account loading must not gate granted onboarding", activity.isFinishing)
            assertEquals(
                MainLauncherActivity::class.java.name,
                shadowOf(activity).nextStartedActivity.component?.className,
            )
            assertEquals("Credential read should still be blocked", 1L, releaseRead.count)
        } finally {
            // Destroy before releasing IO: the cancelled snapshot must not keep the
            // Activity alive or require the permission flow to await account loading.
            controller.pause().stop().destroy()
            releaseRead.countDown()
            await { lifecycleJob.isCompleted }
        }
        assertTrue("Expected the real background account read", protectedAccesses.isNotEmpty())
        assertFalse(protectedAccesses.any { it.startsWith("MAIN:") })
    }

    private fun cacheFeature(enabled: Boolean) {
        Prefs.setFeatureEnabled(app, enabled)
        // PAUSED Robolectric time keeps this process-local cache fresh. refreshSettings
        // exercises its real path while returning before Api.featureSettings/network.
        featureCache.record(Clock.elapsed(), FeatureSettings(enabled))
    }

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache")
            .apply { isAccessible = true }.set(null, store)
    }

    private fun observeProtectedStore(beforeBackgroundRead: () -> Unit = {}): SharedPreferences {
        fun accessed(operation: String) {
            val onMain = Looper.myLooper() == Looper.getMainLooper()
            protectedAccesses += "${if (onMain) "MAIN" else "IO"}:$operation"
            if (onMain) throw AssertionError("Protected state accessed on the UI thread: $operation")
            beforeBackgroundRead()
        }
        return object : SharedPreferences by protectedStore {
            override fun getString(key: String?, defValue: String?): String? {
                accessed("getString:$key")
                return protectedStore.getString(key, defValue)
            }
            override fun getLong(key: String?, defValue: Long): Long {
                accessed("getLong:$key")
                return protectedStore.getLong(key, defValue)
            }
            override fun getBoolean(key: String?, defValue: Boolean): Boolean {
                accessed("getBoolean:$key")
                return protectedStore.getBoolean(key, defValue)
            }
            override fun contains(key: String?): Boolean {
                accessed("contains:$key")
                return protectedStore.contains(key)
            }
            override fun edit(): SharedPreferences.Editor {
                accessed("edit")
                return protectedStore.edit()
            }
        }
    }

    private fun visibleText(root: View): List<String> {
        if (root.visibility != View.VISIBLE) return emptyList()
        val text = if (root is TextView) listOf(root.text.toString()) else emptyList()
        return text + if (root is ViewGroup) {
            (0 until root.childCount).flatMap { visibleText(root.getChildAt(it)) }
        } else emptyList()
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!predicate() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Activity startup did not reach the expected boundary", predicate())
    }
}

package ir.faipco.portal

import android.app.Application
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.browser.customtabs.CustomTabsService
import com.google.androidbrowserhelper.trusted.LauncherActivity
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowActivity
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Uses ABH's real onCreate guards, but replaces the final browser call: no browser or HTTP. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], shadows = [NoBrowserLauncherShadow::class])
class MainLauncherLifecycleTest {
    private lateinit var ctx: Context
    private lateinit var protectedStore: SharedPreferences

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("faipco", Context.MODE_PRIVATE).edit().clear().commit()
        protectedStore = ctx.getSharedPreferences("faipco_launch_lifecycle_test", Context.MODE_PRIVATE)
        protectedStore.edit().clear().commit()
        setProtectedStore(protectedStore)
        NoBrowserLauncherShadow.urls.clear()
    }

    @After
    fun tearDown() = setProtectedStore(null)

    private fun setProtectedStore(store: SharedPreferences?) {
        Prefs::class.java.getDeclaredField("secureCache").apply { isAccessible = true }.set(null, store)
    }

    private fun intent(newTask: Boolean = true): Intent = Intent(ctx, MainLauncherActivity::class.java)
        .setData(Uri.parse("${BuildConfig.PORTAL_URL}/profile#link=caller"))
        .apply { if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    @Test
    fun abhRestoredAlreadyLaunchedActivityFinishesWithoutPreparingNonce() {
        val state = Bundle().apply {
            putBoolean("android.support.customtabs.trusted.BROWSER_WAS_LAUNCHED_KEY", true)
        }
        val controller = Robolectric.buildActivity(MainLauncherActivity::class.java, intent()).create(state)
        try {
            assertTrue(controller.get().isFinishing)
            assertFalse(protectedStore.contains("link_id"))
            assertTrue(NoBrowserLauncherShadow.urls.isEmpty())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun abhTaskRestartFinishesFirstActivityWithoutPreparingNonce() {
        val controller = Robolectric.buildActivity(MainLauncherActivity::class.java, intent(newTask = false)).create()
        try {
            assertTrue(controller.get().isFinishing)
            val restarted = shadowOf(controller.get()).nextStartedActivity
            assertNotNull(restarted)
            assertTrue(restarted.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            assertFalse(protectedStore.contains("link_id"))
            assertTrue(NoBrowserLauncherShadow.urls.isEmpty())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun cachedOffActivityLaunchesSanitizedPortalWithoutProtectedReads() {
        Prefs.setFeatureEnabled(ctx, false)
        setProtectedStore(object : SharedPreferences by protectedStore {
            override fun getString(key: String?, defValue: String?): String? = error("Unexpected protected read")
            override fun edit(): SharedPreferences.Editor = error("Unexpected protected write")
        })
        val controller = Robolectric.buildActivity(MainLauncherActivity::class.java, intent()).create()
        try {
            await { NoBrowserLauncherShadow.urls.isNotEmpty() }
            assertEquals(listOf("${BuildConfig.PORTAL_URL}/profile?source=android-app"), NoBrowserLauncherShadow.urls.toList())
            assertFalse(protectedStore.contains("link_id"))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun storageFailureUsesExternalCustomTabsOnlyBrowserInsteadOfOurVerifiedEntryActivity() {
        val browserPackage = "test.browser.customtabs"
        val application = ApplicationInfo().apply { packageName = browserPackage; enabled = true }
        val browserActivity = ActivityInfo().apply {
            packageName = browserPackage
            name = "$browserPackage.BrowserActivity"
            applicationInfo = application
            enabled = true
            exported = true
        }
        val browserService = ServiceInfo().apply {
            packageName = browserPackage
            name = "$browserPackage.CustomTabsService"
            applicationInfo = application
            enabled = true
            exported = true
        }
        val packageInfo = PackageInfo().apply {
            packageName = browserPackage
            applicationInfo = application
            // Robolectric creates intent-filter maps when a component is added through
            // addOrUpdate, not when it arrives inside installPackage's component arrays.
            activities = emptyArray()
            services = emptyArray()
        }
        val pm = shadowOf(ctx.packageManager)
        pm.installPackage(packageInfo)
        pm.addOrUpdateActivity(browserActivity)
        pm.addOrUpdateService(browserService)
        pm.addIntentFilterForActivity(ComponentName(browserPackage, browserActivity.name),
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("http")
                addDataScheme("https")
            })
        pm.addIntentFilterForService(ComponentName(browserPackage, browserService.name),
            IntentFilter(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION))
        setProtectedStore(object : SharedPreferences by protectedStore {
            override fun edit(): SharedPreferences.Editor = throw IOException("Protected storage unavailable")
        })
        val controller = Robolectric.buildActivity(MainLauncherActivity::class.java, intent()).create()
        try {
            await { controller.get().isFinishing }
            val external = shadowOf(controller.get()).nextStartedActivity
            assertEquals(browserPackage, external.`package`)
            assertEquals("${BuildConfig.PORTAL_URL}/profile?source=android-app", external.dataString)
            assertTrue(NoBrowserLauncherShadow.urls.isEmpty())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun destroyingActivityDuringDurableWriteCancelsBrowserAndCleansOnlyUnlaunchedNonce() {
        val committed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        setProtectedStore(object : SharedPreferences by protectedStore {
            override fun edit(): SharedPreferences.Editor {
                val actual = protectedStore.edit()
                return object : SharedPreferences.Editor by actual {
                    override fun commit(): Boolean {
                        val result = actual.commit()
                        if (first.compareAndSet(true, false)) {
                            committed.countDown()
                            check(release.await(5, TimeUnit.SECONDS))
                        }
                        return result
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
        val controller = Robolectric.buildActivity(MainLauncherActivity::class.java, intent()).create()
        try {
            await { committed.count == 0L }
            controller.destroy()
        } finally {
            release.countDown()
        }
        await { !protectedStore.contains("link_id") }
        assertTrue(NoBrowserLauncherShadow.urls.isEmpty())
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!predicate() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Asynchronous launch did not reach the expected boundary", predicate())
    }
}

@Implements(LauncherActivity::class)
class NoBrowserLauncherShadow : ShadowActivity() {
    @RealObject
    private lateinit var activity: LauncherActivity

    @Implementation
    fun launchTwa() {
        val getter = activity.javaClass.getDeclaredMethod("getLaunchingUrl").apply { isAccessible = true }
        urls += getter.invoke(activity).toString()
        val handoff = activity.javaClass.getDeclaredField("handoff").apply { isAccessible = true }.get(activity)
        handoff.javaClass.getDeclaredMethod("complete").apply { isAccessible = true }.invoke(handoff)
    }

    companion object {
        val urls = ConcurrentLinkedQueue<String>()
    }
}

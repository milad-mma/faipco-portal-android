package ir.faipco.portal

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.trusted.Token
import com.google.androidbrowserhelper.trusted.SharedPreferencesTokenStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class BrowserProviderTest {
    private lateinit var app: Application
    private lateinit var pm: PackageManager
    private val chrome = "com.android.chrome"
    private val previousBrowser = "test.browser.previous"
    private val otherBrowser = "test.browser.other"

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        pm = app.packageManager
        app.getSharedPreferences("faipco_browser_provider", Context.MODE_PRIVATE)
            .edit().clear().commit()
        SharedPreferencesTokenStore(app).store(null)
    }

    @Test
    fun freshInstallUsesPreferredCapableBrowser() {
        installBrowser(otherBrowser, priority = 100)
        installBrowser(chrome, priority = 0)

        assertEquals(otherBrowser, BrowserProvider.select(app))
    }

    @Test
    fun rememberedBrowserSurvivesLaterChromeInstallationAndDefaultChanges() {
        installBrowser(previousBrowser)
        assertEquals(previousBrowser, BrowserProvider.select(app))

        installBrowser(chrome, priority = 100)
        installBrowser(otherBrowser, priority = 200)

        assertEquals(previousBrowser, BrowserProvider.select(app))
    }

    @Test
    fun upgradingReusesAbhCertificateBoundProviderBeforeConsideringChrome() {
        installBrowser(previousBrowser)
        val oldToken = Token.create(previousBrowser, pm)
        assertNotNull(oldToken)
        SharedPreferencesTokenStore(app).store(oldToken)
        installBrowser(chrome, priority = 100)

        assertEquals(previousBrowser, BrowserProvider.select(app))
        // Selection must not rewrite ABH's notification-delegation identity.
        assertEquals(oldToken!!.serialize().toList(), SharedPreferencesTokenStore(app).load()!!.serialize().toList())
    }

    @Test
    fun upgradeTokenDoesNotMatchAReplacementWithAnotherSigningCertificate() {
        installBrowser(previousBrowser, certificate = 1)
        val oldToken = Token.create(previousBrowser, pm)!!
        SharedPreferencesTokenStore(app).store(oldToken)
        installBrowser(previousBrowser, certificate = 2)
        installBrowser(chrome, priority = 10)
        installBrowser(otherBrowser, priority = 100)
        assertFalse(oldToken.matches(previousBrowser, pm))

        assertEquals(otherBrowser, BrowserProvider.select(app))
    }

    @Test
    fun fallbackFindsTwaBrowserBehindPreferredCustomTabsOnlyBrowser() {
        installBrowser(otherBrowser, priority = 100, advertisesTwa = false)
        installBrowser(previousBrowser, priority = 0)

        assertEquals(previousBrowser, BrowserProvider.select(app))
    }

    @Test
    fun legacyChromeWithARealCustomTabsServiceCanSupportTwaWithoutTheCategory() {
        installBrowser(chrome, advertisesTwa = false, versionCode = 362600000)

        assertEquals(chrome, BrowserProvider.select(app))
    }

    @Test
    fun unsupportedChromeKeepsAbhCustomTabFallbackInsteadOfBeingForcedToTwa() {
        installBrowser(chrome, advertisesTwa = false, versionCode = 362599999)

        assertNull(BrowserProvider.select(app))
    }

    @Test
    fun installedChromeWithoutCustomTabsServiceCannotBeExplicitTwaProvider() {
        installBrowser(chrome, hasService = false)

        assertNull(BrowserProvider.select(app))
    }

    @Test
    fun serviceAloneWithoutBrowserActivityCannotBeExplicitTwaProvider() {
        installBrowser(chrome, hasBrowserActivity = false)

        assertNull(BrowserProvider.select(app))
    }

    @Test
    fun nonExportedCustomTabsServiceCannotBeExplicitTwaProvider() {
        installBrowser(chrome, serviceExported = false)

        assertNull(BrowserProvider.select(app))
    }

    @Test
    fun unusablePreferredBrowserDoesNotHideAValidTwaAlternative() {
        installBrowser(chrome, priority = 200, serviceExported = false)
        installBrowser(otherBrowser, priority = 100)

        assertEquals(otherBrowser, BrowserProvider.select(app))
    }

    @Test
    fun disabledChromeApplicationFallsBackToAnEnabledTwaBrowser() {
        installBrowser(chrome)
        installBrowser(otherBrowser)
        pm.setApplicationEnabledSetting(
            chrome, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0,
        )

        assertEquals(otherBrowser, BrowserProvider.select(app))
    }

    @Test
    fun disabledServiceInvalidatesAndDropsTheSavedProvider() {
        installBrowser(previousBrowser)
        assertEquals(previousBrowser, BrowserProvider.select(app))
        val service = ComponentName(previousBrowser, "$previousBrowser.CustomTabsService")
        pm.setComponentEnabledSetting(service, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertNull(BrowserProvider.select(app))

        pm.setComponentEnabledSetting(service, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, 0)
        installBrowser(otherBrowser, priority = 100)
        // If the disabled choice had remained saved, it would incorrectly win again.
        assertEquals(otherBrowser, BrowserProvider.select(app))
    }

    @Test
    fun removedBrowserIsReplacedAndItsLaterReinstallationDoesNotSwitchTheUserBack() {
        installBrowser(previousBrowser, priority = 100)
        installBrowser(otherBrowser, priority = 0)
        assertEquals(previousBrowser, BrowserProvider.select(app))

        // removePackage alone leaves stale resolver entries in Robolectric 4.14.1.
        shadowOf(pm).removeActivity(ComponentName(previousBrowser, "$previousBrowser.BrowserActivity"))
        shadowOf(pm).removeService(ComponentName(previousBrowser, "$previousBrowser.CustomTabsService"))
        shadowOf(pm).removePackage(previousBrowser)
        assertEquals(otherBrowser, BrowserProvider.select(app))
        installBrowser(previousBrowser, priority = 200)
        installBrowser(chrome, priority = 300)

        assertEquals(otherBrowser, BrowserProvider.select(app))
    }

    @Test
    fun noTwaBrowserLeavesProviderSelectionAndFallbackToAbh() {
        installBrowser(otherBrowser, advertisesTwa = false)

        assertNull(BrowserProvider.select(app))
        assertFalse(BrowserProvider.warmUp(app, null))
    }

    @Test
    fun samsungProfileIsRetainedWhenChromeIsInstalled() {
        val samsung = "com.sec.android.app.sbrowser"
        installBrowser(samsung)
        assertEquals(samsung, BrowserProvider.select(app))
        installBrowser(chrome, priority = 100)
        assertEquals(samsung, BrowserProvider.select(app))
    }

    @Suppress("DEPRECATION")
    private fun installBrowser(
        packageName: String,
        priority: Int = 0,
        advertisesTwa: Boolean = true,
        hasService: Boolean = true,
        hasBrowserActivity: Boolean = true,
        serviceExported: Boolean = true,
        versionCode: Int = 500000000,
        certificate: Int = 1,
    ) {
        val application = ApplicationInfo().apply {
            this.packageName = packageName
            enabled = true
        }
        val activity = ActivityInfo().apply {
            this.packageName = packageName
            name = "$packageName.BrowserActivity"
            applicationInfo = application
            enabled = true
            exported = true
        }
        val service = ServiceInfo().apply {
            this.packageName = packageName
            name = "$packageName.CustomTabsService"
            applicationInfo = application
            enabled = true
            exported = serviceExported
        }
        // Robolectric 4.14.1 has no hasSigningCertificate implementation on API 34.
        // Two synthetic signers exercise Token's real package + certificate-set
        // comparison without replacing Token.matches or changing production code.
        val testSignatures = arrayOf(
            Signature(byteArrayOf(certificate.toByte(), 10, 20, 30)),
            Signature(byteArrayOf(90, 80, 70, 60)),
        )
        val signing = SigningInfo().apply {
            shadowOf(this).setSignatures(testSignatures)
        }
        val pkg = PackageInfo().apply {
            this.packageName = packageName
            this.versionCode = versionCode
            applicationInfo = application
            // Register components separately: installPackage does not create the
            // component-filter maps used by Robolectric's real intent resolution.
            activities = emptyArray()
            services = emptyArray()
            signatures = testSignatures
            signingInfo = signing
        }
        shadowOf(pm).installPackage(pkg)
        if (hasBrowserActivity) {
            shadowOf(pm).addOrUpdateActivity(activity)
            shadowOf(pm).addIntentFilterForActivity(
                ComponentName(packageName, activity.name),
                IntentFilter(Intent.ACTION_VIEW).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addDataScheme("http")
                    addDataScheme("https")
                    this.priority = priority
                },
            )
        }
        if (hasService) {
            shadowOf(pm).addOrUpdateService(service)
            shadowOf(pm).addIntentFilterForService(
                ComponentName(packageName, service.name),
                IntentFilter(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION).apply {
                    if (advertisesTwa) addCategory(CustomTabsService.TRUSTED_WEB_ACTIVITY_CATEGORY)
                },
            )
        }
    }
}

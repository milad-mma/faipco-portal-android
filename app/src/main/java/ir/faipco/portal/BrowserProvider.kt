package ir.faipco.portal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.annotation.WorkerThread
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsService
import com.google.androidbrowserhelper.trusted.ChromeLegacyUtils
import com.google.androidbrowserhelper.trusted.SharedPreferencesTokenStore

/**
 * Keeps the same browser's profile across launches and app upgrades. Browser cookies and
 * web storage remain entirely inside that browser; this class only remembers its package.
 */
internal object BrowserProvider {
    private const val STORE = "faipco_browser_provider"
    private const val PACKAGE = "package"
    private const val HAS_HISTORY = "has_history"
    private const val CHROME_STABLE = "com.android.chrome"

    /**
     * An explicit TwaLauncher package unconditionally selects TWA mode in ABH 2.5.0.
     * Return a package only after checking its capability; null keeps ABH's normal
     * Custom Tab/browser fallback. Package queries and preferences run off the UI thread.
     */
    @WorkerThread
    @Synchronized
    fun select(context: Context): String? {
        val app = context.applicationContext
        val preferences = app.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        return try {
            val pm = app.packageManager
            val remembered = preferences.getString(PACKAGE, null)
            val candidates = supportedProviders(pm)
            if (remembered != null && remembered in candidates) return remembered

            var hasHistory = remembered != null || preferences.getBoolean(HAS_HISTORY, false)
            val previousToken = try {
                SharedPreferencesTokenStore(app).load()
            } catch (_: RuntimeException) {
                // An unreadable old token is not evidence of a fresh install.
                hasHistory = true
                null
            }
            if (previousToken != null) hasHistory = true

            // ABH already stored a certificate-bound browser identity on previous TWA
            // launches. Reuse it when upgrading from a version without our preference.
            val previousProvider = previousToken?.let { token ->
                candidates.firstOrNull { candidate ->
                    try {
                        token.matches(candidate, pm)
                    } catch (_: RuntimeException) {
                        false
                    }
                }
            }
            val selected = previousProvider
                ?: CHROME_STABLE.takeIf { !hasHistory && it in candidates }
                // The set already follows ABH's default-first browser order. A broken
                // preferred service must not hide a usable TWA browser later in it.
                ?: candidates.firstOrNull()

            remember(preferences, selected, hasHistory || selected != null)
            selected
        } catch (_: RuntimeException) {
            // Browser removal or a PackageManager failure must not prevent portal entry.
            remember(preferences, null, true)
            null
        }
    }

    /**
     * Optional during the setup/permission screen, using the already selected package.
     * This only starts asynchronous browser initialization; its result is not a readiness
     * signal, and portal launch must never wait for it. No URL or credentials are sent.
     */
    fun warmUp(context: Context, providerPackage: String?): Boolean {
        if (providerPackage == null) return false
        return try {
            CustomTabsClient.connectAndInitialize(context.applicationContext, providerPackage)
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun remember(preferences: SharedPreferences, selected: String?, hasHistory: Boolean) {
        try {
            val editor = preferences.edit().putBoolean(HAS_HISTORY, hasHistory)
            if (selected == null) editor.remove(PACKAGE) else editor.putString(PACKAGE, selected)
            editor.apply()
        } catch (_: RuntimeException) {
            // A failed preference write does not invalidate this launch's browser choice.
        }
    }

    @Suppress("DEPRECATION") // These PackageManager overloads also support Android 6–12.
    private fun supportedProviders(pm: PackageManager): Set<String> {
        // Keep ABH 2.5's definition of a browser and its default-first ordering.
        val browserIntent = Intent(Intent.ACTION_VIEW)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setData(Uri.fromParts("http", "", null))
        val browsers = (
            pm.queryIntentActivities(browserIntent, PackageManager.MATCH_DEFAULT_ONLY) +
                pm.queryIntentActivities(browserIntent, PackageManager.MATCH_ALL)
            ).mapNotNull { it.activityInfo }
            .filter { usableComponent(pm, it) }
            .mapTo(linkedSetOf()) { it.packageName }

        val services = pm.queryIntentServices(
            Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION),
            PackageManager.GET_RESOLVED_FILTER,
        )
        val supported = services.mapNotNull { result ->
            val service = result.serviceInfo ?: return@mapNotNull null
            if (service.packageName !in browsers || !usableComponent(pm, service)) {
                return@mapNotNull null
            }
            val supportsTwa = result.filter?.hasCategory(
                CustomTabsService.TRUSTED_WEB_ACTIVITY_CATEGORY,
            ) == true || ChromeLegacyUtils.supportsTrustedWebActivities(pm, service.packageName)
            service.packageName.takeIf { supportsTwa }
        }.toSet()
        return browsers.filterTo(linkedSetOf()) { it in supported }
    }

    private fun usableComponent(pm: PackageManager, info: ComponentInfo): Boolean {
        if (!info.exported) return false
        return try {
            enabled(pm.getApplicationEnabledSetting(info.packageName), info.applicationInfo?.enabled == true) &&
                enabled(pm.getComponentEnabledSetting(ComponentName(info.packageName, info.name)), info.enabled)
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun enabled(setting: Int, manifestDefault: Boolean): Boolean = when (setting) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestDefault
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }
}

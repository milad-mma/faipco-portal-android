package ir.faipco.portal

import android.net.Uri
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.trusted.TrustedWebActivityIntentBuilder
import com.google.androidbrowserhelper.trusted.LauncherActivity
import com.google.androidbrowserhelper.trusted.TwaLauncher
import com.google.androidbrowserhelper.trusted.TwaProviderPicker
import com.google.androidbrowserhelper.trusted.splashscreens.SplashScreenStrategy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * پرتال را در TWA (Chrome تمام‌صفحه) باز می‌کند. پارامتر source=android-app به آدرس اضافه می‌شود تا پرتال بداند
 * داخل اپ است، و یک کد تصادفی تازه در بخش # آدرس (#link=...) برای اتصال خودکار گوشی به حساب: پرتال بعد از ورود
 * کاربر آن را وصل می‌کند و LinkWorker در پس‌زمینه توکن دستگاه را می‌گیرد؛ کاربر هیچ کاری انجام نمی‌دهد.
 * ورود اصلی اپ EntryActivity است (اولین اجرا: صفحه‌ی دسترسی‌ها).
 */
class MainLauncherActivity : LauncherActivity() {
    private var launchingUrl: Uri? = null
    private var preparationAllowed = false
    private var selectedBrowserPackage: String? = null
    private val launchScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var handoff: BrowserHandoff? = null
    private var activeLauncher: TwaLauncher? = null

    override fun shouldLaunchImmediately(): Boolean {
        // ABH calls this only after duplicate-Activity, new-task and restored-launch
        // checks. Use its supported asynchronous hook instead of delaying onCreate.
        preparationAllowed = true
        return false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!preparationAllowed || isFinishing || isDestroyed) return
        val incomingUrl = super.getLaunchingUrl().toString()
        launchScope.launch {
            PortalLaunchPreparation.launch(
                ctx = applicationContext,
                incomingUrl = incomingUrl,
                canLaunch = { !isFinishing && !isDestroyed },
                launchBrowser = { url, acknowledge -> launchAndAwaitHandoff(url, acknowledge) },
                startLinking = { id -> Work.startLinking(applicationContext, id) },
                prepareBrowser = { selectedBrowserPackage = BrowserProvider.select(applicationContext) },
                launchFallback = { url ->
                    TwaLauncher.CCT_FALLBACK_STRATEGY.launch(
                        this@MainLauncherActivity, TrustedWebActivityIntentBuilder(Uri.parse(url)),
                        fallbackProvider(), null,
                    )
                    finish()
                },
            )
            if (!isFinishing && !isDestroyed && Prefs.featureEnabled(applicationContext)) {
                AppStartup.syncAfterLaunch(applicationContext)
            }
        }
    }

    override fun getLaunchingUrl(): Uri {
        return launchingUrl ?: Uri.parse(PortalLaunchUrl.build(
            super.getLaunchingUrl().toString(), BuildConfig.PORTAL_URL, null,
        ))
    }

    private suspend fun launchAndAwaitHandoff(url: String, acknowledge: () -> Unit) {
        val request = BrowserHandoff(acknowledge)
        handoff = request
        launchingUrl = Uri.parse(url)
        try {
            try {
                // This bounds browser service/splash initialization only. It never waits
                // for page rendering, login or a portal HTTP response.
                withTimeout(10_000L) {
                    launchTwa()
                    request.completed.await()
                }
            } catch (e: TimeoutCancellationException) {
                if (!request.acknowledged) {
                    // ABH ignores a failed service bind; do not leave a loading Activity
                    // forever or bind a second time. Its normal synchronous Custom Tab
                    // fallback uses the same browser/profile and the same durable nonce.
                    activeLauncher?.destroy()
                    if (isFinishing || isDestroyed) throw e
                    TwaLauncher.CCT_FALLBACK_STRATEGY.launch(
                        this, TrustedWebActivityIntentBuilder(Uri.parse(url)),
                        fallbackProvider(), Runnable { request.complete() },
                    )
                    request.completed.await()
                }
            }
        } finally {
            // Execute on Main before cancellation can release the preparation mutex and
            // discard the nonce. A late splash/service callback must not navigate with it.
            if (!request.acknowledged) activeLauncher?.destroy()
        }
    }

    private fun fallbackProvider(): String? = selectedBrowserPackage
        ?: activeLauncher?.providerPackage
        ?: TwaProviderPicker.pickProvider(packageManager).provider

    override fun createTwaLauncher(): TwaLauncher {
        val request = checkNotNull(handoff)
        return object : TwaLauncher(this@MainLauncherActivity, selectedBrowserPackage) {
            private var closed = false

            override fun launch(
                builder: TrustedWebActivityIntentBuilder,
                callback: CustomTabsCallback,
                splash: SplashScreenStrategy?,
                completion: Runnable?,
                fallback: TwaLauncher.FallbackStrategy,
            ) {
                request.abhCompletion = completion
                super.launch(builder, callback, splash, Runnable {
                    if (!closed) request.complete()
                }, TwaLauncher.FallbackStrategy { context, intentBuilder, provider, finished ->
                    if (!closed) fallback.launch(context, intentBuilder, provider, finished)
                })
            }

            override fun destroy() {
                if (closed) return
                closed = true
                try {
                    super.destroy()
                } catch (_: IllegalArgumentException) {
                    // ABH keeps a connection object even when bindService returned false;
                    // unbindService then reports "Service not registered". Remain closed.
                }
            }
        }.also { activeLauncher = it }
    }

    private class BrowserHandoff(private val acknowledge: () -> Unit) {
        val completed = CompletableDeferred<Unit>()
        var acknowledged = false
            private set
        var abhCompletion: Runnable? = null

        fun complete() {
            if (acknowledged) return
            acknowledged = true
            try {
                try {
                    acknowledge()
                } finally {
                    // Preserve ABH's private mBrowserWasLaunched lifecycle state even
                    // if scheduling the already-delivered nonce failed.
                    abhCompletion?.run()
                }
                completed.complete(Unit)
            } catch (e: Exception) {
                // A scheduling error after the browser opened must not provoke another
                // navigation or delete its nonce; settle the waiter even on this path.
                completed.completeExceptionally(e)
            }
        }
    }

    override fun onDestroy() {
        activeLauncher?.destroy()
        launchScope.cancel()
        super.onDestroy()
    }
}

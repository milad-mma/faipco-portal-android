package ir.faipco.portal

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Browser selection and nonce persistence run off Main; browser launch never waits for HTTP. */
internal object PortalLaunchPreparation {
    // Multiple real deep links may create multiple LauncherActivities. Keep each durable
    // nonce and its browser handoff together; an older IO result must not launch after B.
    private val launchMutex = Mutex()

    suspend fun launch(
        ctx: Context,
        incomingUrl: String?,
        canLaunch: () -> Boolean,
        launchBrowser: suspend (String, () -> Unit) -> Unit,
        startLinking: (String) -> Unit,
        reportFailure: (Exception) -> Unit = { Diag.report(ctx, "PortalLaunchPreparation", it) },
        prepareBrowser: () -> Unit = {},
        launchFallback: suspend (String) -> Unit = { url -> launchBrowser(url, {}) },
    ): Unit = launchMutex.withLock {
        var pending: PendingLink? = null
        var handedToBrowser = false
        val unlinkedUrl = PortalLaunchUrl.build(incomingUrl, BuildConfig.PORTAL_URL, null)
        try {
            withContext(Dispatchers.IO) {
                prepareBrowser()
                // The cached OFF path touches neither the Keystore nor pending credentials.
                // Read on IO as the public feature refresh can finish during dispatch.
                if (Prefs.featureEnabled(ctx)) pending = Prefs.beginLink(ctx)
            }
            currentCoroutineContext().ensureActive()
            if (!canLaunch()) return@withLock
            // A feature-off response can arrive while the durable write is in progress.
            // Do not give that nonce to the browser or schedule its registration.
            if (pending != null && !Prefs.featureEnabled(ctx)) {
                withContext(Dispatchers.IO) { Prefs.discardLink(ctx, pending!!.id) }
                pending = null
            }
            currentCoroutineContext().ensureActive()
            if (!canLaunch()) return@withLock
            val installation = withContext(Dispatchers.IO) { if (pending != null) Prefs.deviceUid(ctx) else null }
            val url = pending?.let { PortalLaunchUrl.build(incomingUrl, BuildConfig.PORTAL_URL, it.nonce, installation) }
                ?: unlinkedUrl
            launchBrowser(url) {
                // The actual browser completion must mark this synchronously, before
                // resuming its suspended caller. Cancellation may win that resumption.
                if (!handedToBrowser) {
                    handedToBrowser = true
                    pending?.let { startLinking(it.id) }
                }
            }
            check(handedToBrowser) { "Browser launch was not acknowledged" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Storage failure must not strand the user on a loading screen. An unlinked
            // launch is still a normal authenticated browser session, never a fake token.
            if (!handedToBrowser && canLaunch()) {
                launchFallback(unlinkedUrl)
            }
            withContext(Dispatchers.IO) { reportFailure(e) }
        } finally {
            if (!handedToBrowser) {
                // Cancellation can occur after commit but before the result returns to
                // Main. Clear only this unlaunched attempt, never a newer launch's nonce.
                withContext(NonCancellable + Dispatchers.IO) {
                    pending?.let { attempt ->
                        try {
                            Prefs.discardLink(ctx, attempt.id)
                        } catch (e: Exception) {
                            reportFailure(e)
                        }
                    }
                }
            }
        }
    }
}

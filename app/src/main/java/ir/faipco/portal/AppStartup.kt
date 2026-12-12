package ir.faipco.portal

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process maintenance must not delay the Activity or Chrome's initial frame. */
internal object AppStartup {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var maintenance: Job? = null

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        maintenance = scope.launch {
            safely(app, "AppStartup") {
                Notifier.retireAttendanceChannel(app)
                Online.update(app)
                // The public feature check remains scheduled even while native integration
                // is off; turning it back on must not require clearing application data.
                Work.schedulePeriodic(app)
                if (!Prefs.featureEnabled(app)) return@safely
                if (Prefs.rebootedSinceLastSeen(app) && Prefs.deviceToken(app) != null) {
                    Work.syncNow(app, forceRegister = true)
                }
                Work.resumeLinking(app)
                Work.reportStatusSoon(app)
                Prefs.session(app)?.let { session ->
                    if (Prefs.diagQueue(app, session).length() > 0) Work.uploadDiagNow(app)
                }
            }
        }
    }

    /** Keep cached geofence restoration on relaunch, independently of browser registration. */
    fun syncAfterLaunch(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            maintenance?.join()
            safely(app, "AppStartup.sync") {
                if (Prefs.featureEnabled(app) && Prefs.deviceToken(app) != null) {
                    Work.syncNow(app, forceRegister = false)
                }
            }
        }
    }

    private suspend fun safely(ctx: Context, where: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.report(ctx, where, e)
        }
    }
}

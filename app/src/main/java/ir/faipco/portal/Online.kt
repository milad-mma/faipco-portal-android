package ir.faipco.portal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.*
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import org.json.JSONObject
import java.util.UUID

/** Observe validated default connectivity only while the process can actually observe it.
 * Never extrapolate a session across a restart, deep sleep or missing callback. */
object Online {
    private val handler by lazy { Handler(HandlerThread("WorkNetwork").apply { start() }.looper) }
    @Volatile private var nextCheck = 0L
    fun presenceConfirmed(present: Boolean) {
        nextCheck = Clock.elapsed() + if (present) 0L else 45_000L
    }
    private var monitor: Monitor? = null
    private fun owner(ctx: Context) = Prefs.session(ctx)?.takeIf {
        it.deviceId != null && Prefs.featureEnabled(ctx) &&
            Prefs.geofenceConfig(ctx)?.optBoolean("work_network") == true
    }

    fun update(ctx: Context) {
        val app = ctx.applicationContext
        handler.post {
            runCatching {
                val session = owner(app)
                if (session == monitor?.session && session != null) return@runCatching
                val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                monitor?.let { old ->
                    handler.removeCallbacks(old)
                    runCatching { cm.unregisterNetworkCallback(old) }
                }
                monitor = null
                val wake = PendingIntent.getBroadcast(app, 9100, Intent(app, ConnectivityReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
                runCatching { cm.unregisterNetworkCallback(wake) }
                if (session != null) {
                    val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
                    val next = Monitor(app, session, cm)
                    if (Build.VERSION.SDK_INT >= 24) cm.registerDefaultNetworkCallback(next)
                    else cm.registerNetworkCallback(request, next)
                    monitor = next
                    next.run()
                    runCatching { cm.registerNetworkCallback(request, wake) }
                }
            }.onFailure { Diag.report(app, "Online.update", it) }
        }
    }

    private class Monitor(val ctx: Context, val session: DeviceSession, val cm: ConnectivityManager) :
        ConnectivityManager.NetworkCallback(), Runnable {
        private var active: Network? = null
        private var started = 0L
        private var lastUpload = -15_000L
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh(network)
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            refresh(if (valid(caps)) null else network)
        private fun valid(c: NetworkCapabilities?) = c != null &&
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        private fun refresh(lost: Network? = null) {
            handler.post { sample(lost, false) }
        }
        override fun run() {
            sample(null, true)
            if (monitor === this) handler.postDelayed(this, 15_000)
        }
        private fun sample(lost: Network?, tick: Boolean) {
            if (monitor !== this) return
            try {
                if (owner(ctx) != session) {
                    active = null
                    update(ctx)
                    return
                }
                val now = Clock.elapsed()
                val net = cm.activeNetwork?.takeIf { valid(cm.getNetworkCapabilities(it)) }
                val previous = active
                if (!tick && previous == net && previous != lost) return
                val duration = now - started
                // A changed network discovered only by polling has no known transition time.
                if (previous != null && duration in 1000L..45_000L && (previous == net || previous == lost || !tick)) {
                    Prefs.withMonitoringState(ctx) {
                        if (owner(ctx) == session) {
                            Prefs.enqueueOnline(ctx, Clock.stampEvent(ctx, JSONObject()
                                .put("id", UUID.randomUUID().toString()).put("length_ms", duration).put("ended", net == null), now))
                        }
                    }
                }
                active = net
                started = now
                if (previous == null && net != null) {
                    nextCheck = 0L
                    lastUpload = -15_000L
                    handler.postDelayed({ sample(null, true) }, 2000L)
                } else if (previous != null && (net == null || (now >= nextCheck && now - lastUpload >= 13_000L))) {
                    lastUpload = now
                    if (Prefs.onlineQueue(ctx, session).length() > 0) Work.uploadOnlineNow(ctx)
                }
            } catch (e: Exception) {
                active = null
                Diag.report(ctx, "Online.sample", e)
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun record(ctx: Context, kind: String) = update(ctx)

    fun setInside(ctx: Context, identity: GeofenceIdentity, siteId: Int, inside: Boolean) {
        Prefs.withGeofenceIdentity(ctx, identity) {
            if (inside) Prefs.setInsideSinceElapsed(ctx, Clock.elapsed())
            val sites = Prefs.insideSites(ctx)
            Prefs.setInsideSites(ctx, if (inside) sites + siteId else sites - siteId)
        }
    }
}

class ConnectivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Online.update(context)
        Prefs.session(context)?.let {
            if (Prefs.queue(context, it).length() > 0) Work.uploadNow(context, fresh = true)
            if (Prefs.onlineQueue(context, it).length() > 0) Work.uploadOnlineNow(context)
        }
    }
}

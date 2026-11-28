package ir.faipco.portal

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** One registration lane: the existing server rotates credentials and consumes each code once. */
internal object DeviceRegistration {
    private val mutex = Mutex()

    enum class LinkResult { CONNECTED, FINISHED }

    /** A fetched/cached configuration may not be applied across a credential replacement. */
    suspend fun withCurrentSession(ctx: Context, expected: DeviceSession, action: suspend () -> Unit): Boolean = mutex.withLock {
        if (Prefs.session(ctx) != expected) return@withLock false
        action()
        true
    }

    suspend fun automatic(ctx: Context, attemptId: String): LinkResult = mutex.withLock {
        // A worker may have waited behind another registration after checking the
        // master switch. Recheck before opening protected state or sending a request.
        if (!Prefs.featureEnabled(ctx)) return@withLock LinkResult.FINISHED
        val pending = Prefs.pendingLink(ctx)?.takeIf { it.id == attemptId }
            ?: return@withLock LinkResult.FINISHED
        if (AutoLinkPolicy.expired(pending.createdElapsedMs, pending.bootCount, Clock.elapsed(), Clock.bootCount(ctx))) {
            Prefs.discardLink(ctx, attemptId)
            return@withLock LinkResult.FINISHED
        }
        val previousSession = Prefs.session(ctx)
        val response = Api.register(pending.nonce, DeviceState.registerInfo(ctx))
        val (token, deviceId) = credentials(response)
        // Persist before another suspension/cancellation point: this one-use response cannot
        // be recovered by repeating the request after the server has consumed the code.
        // Launching the browser again may replace only the pending attempt during HTTP.
        // Keep that newer attempt and save this issued credential unless a different
        // credential was installed in the meantime.
        if (!Prefs.completeLink(ctx, attemptId, previousSession, token, deviceId)) {
            return@withLock LinkResult.FINISHED
        }
        if (previousSession?.deviceId != deviceId) WidgetSummary.clear(ctx)
        WidgetSummary.schedule(ctx)
        Work.syncNow(ctx, forceRegister = true)
        LinkResult.CONNECTED
    }

    suspend fun manual(ctx: Context, code: String) = mutex.withLock {
        val (token, deviceId) = credentials(Api.register(code, DeviceState.registerInfo(ctx)))
        WidgetSummary.clear(ctx)
        Prefs.setRegistration(ctx, token, deviceId)
        WidgetSummary.schedule(ctx)
        Work.syncNow(ctx, forceRegister = true)
    }

    suspend fun revoked(ctx: Context, rejectedToken: String) = mutex.withLock {
        if (Prefs.clearSessionIfToken(ctx, rejectedToken)) {
            WidgetSummary.clear(ctx)
            GeofenceController.clear(ctx)
        }
    }

    private fun credentials(response: JSONObject): Pair<String, Long> {
        val token = response.getString("device_token")
        val deviceId = response.getLong("device_id")
        require(token.isNotBlank() && token != "null" && deviceId > 0) { "Invalid device registration response" }
        return token to deviceId
    }
}

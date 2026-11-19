package ir.faipco.portal

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.IOException

/**
 * ثبت محدوده‌های سایت‌ها در سیستم‌عامل. اپ بعد از ثبت می‌خوابد؛ خود اندروید با کمترین مصرف (دکل و Wi-Fi)
 * تغییر محل را دنبال می‌کند و فقط لحظه‌ی ورود/خروج GeofenceReceiver را بیدار می‌کند. سرویس دائمی در کار نیست.
 *
 * - گوشی دارای سرویس‌های گوگل: GeofencingClient (ورود = DWELL بعد از مکث loitering، خروج = EXIT؛ ENTER فقط برای
 *   «آنلاین در محیط کار» که باید از لحظه‌ی رسیدن به مرز محدوده شروع شود).
 * - گوشی بدون سرویس‌های گوگل: موتور داخلی اندروید (LocationManager.addProximityAlert) با ورود/خروج.
 */
object GeofenceController {
    private const val TAG = "FaipcoGeofence"
    const val EXTRA_SITE_ID = "site_id"
    const val EXTRA_ENGINE = "engine"
    const val EXTRA_DEVICE_ID = "device_id"
    const val EXTRA_GENERATION = "geofence_generation"
    private const val GMS_REQUEST_CODE = 9000
    private val lifecycleMutex = Mutex()

    private fun mutableFlag() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    private fun scope(intent: Intent, identity: GeofenceIdentity?, engine: String, siteId: Int? = null): Intent {
        if (identity == null) return intent // Legacy identity is used only to remove old registrations.
        val uri = Uri.Builder().scheme("faipco-geofence").authority(engine)
            .appendPath(identity.deviceId.toString()).appendPath(identity.generation)
        if (siteId != null) uri.appendPath(siteId.toString())
        return intent.setData(uri.build()).putExtra(EXTRA_DEVICE_ID, identity.deviceId)
            .putExtra(EXTRA_GENERATION, identity.generation)
    }

    fun identity(intent: Intent): GeofenceIdentity? {
        val deviceId = intent.getLongExtra(EXTRA_DEVICE_ID, 0L).takeIf { it > 0L } ?: return null
        val generation = intent.getStringExtra(EXTRA_GENERATION)?.takeIf { it.isNotBlank() } ?: return null
        val uri = intent.data ?: return null
        val engine = intent.getStringExtra(EXTRA_ENGINE)
        if (uri.scheme != "faipco-geofence" || engine !in setOf("gms", "platform") || uri.authority != engine) return null
        val expectedPath = mutableListOf(deviceId.toString(), generation)
        if (engine == "platform") {
            val siteId = intent.getIntExtra(EXTRA_SITE_ID, -1).takeIf { it >= 0 } ?: return null
            expectedPath += siteId.toString()
        }
        if (uri.pathSegments != expectedPath) return null
        return GeofenceIdentity(deviceId, generation)
    }

    private fun gmsIntent(ctx: Context, identity: GeofenceIdentity?): PendingIntent {
        val intent = Intent(ctx, GeofenceReceiver::class.java).putExtra(EXTRA_ENGINE, "gms")
        return PendingIntent.getBroadcast(ctx, GMS_REQUEST_CODE, scope(intent, identity, "gms"), PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag())
    }

    private fun platformIntent(ctx: Context, siteId: Int, identity: GeofenceIdentity?): PendingIntent {
        val intent = Intent(ctx, GeofenceReceiver::class.java)
            .setAction("ir.faipco.portal.PROXIMITY.$siteId")
            .putExtra(EXTRA_ENGINE, "platform")
            .putExtra(EXTRA_SITE_ID, siteId)
        return PendingIntent.getBroadcast(ctx, 10000 + siteId, scope(intent, identity, "platform", siteId), PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag())
    }

    /** همه‌ی محدوده‌های ثبت‌شده‌ی قبلی (هر دو موتور) را برمی‌دارد. */
    @SuppressLint("MissingPermission")
    suspend fun clear(ctx: Context, expectedSession: DeviceSession? = Prefs.session(ctx)) =
        lifecycleMutex.withLock { clearLocked(ctx, expectedSession) }

    @SuppressLint("MissingPermission")
    private suspend fun clearLocked(ctx: Context, expectedSession: DeviceSession?): Boolean {
        val previous = Prefs.deactivateGeofences(ctx, expectedSession) ?: return false
        Online.update(ctx)
        var removed = true
        val hasGms = DeviceState.hasGms(ctx)
        // Invalidate local callbacks first. Delayed broadcasts remain rejected even if OS
        // removal fails or this coroutine is cancelled while waiting for Play services.
        for (identity in listOfNotNull(previous.identity) + listOf<GeofenceIdentity?>(null)) {
            try {
                LocationServices.getGeofencingClient(ctx).removeGeofences(gmsIntent(ctx, identity)).await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Old registrations carry their old generation and cannot affect a new one.
                if (hasGms) removed = false
            }
        }
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (id in previous.siteIds) {
            runCatching { lm.removeProximityAlert(platformIntent(ctx, id, previous.identity)) }.onFailure { removed = false }
            if (previous.identity != null) {
                runCatching { lm.removeProximityAlert(platformIntent(ctx, id, null)) }.onFailure { removed = false }
            }
        }
        return removed
    }

    /**
     * پیکربندی را ثبت می‌کند اگر عوض شده یا force (بعد از ری‌استارت گوشی سیستم محدوده‌ها را پاک می‌کند).
     * خروجی: true اگر محدوده‌ها الان ثبت‌اند.
     */
    @SuppressLint("MissingPermission")
    suspend fun apply(ctx: Context, config: JSONObject, force: Boolean, owner: DeviceSession): Boolean =
        lifecycleMutex.withLock { applyLocked(ctx, config, force, owner) }

    @SuppressLint("MissingPermission")
    private suspend fun applyLocked(ctx: Context, config: JSONObject, force: Boolean, owner: DeviceSession): Boolean {
        if (Prefs.session(ctx) != owner || Prefs.geofenceConfig(ctx) == null) return false
        val version = config.optString("version")
        if (!Prefs.featureEnabled(ctx)) { // قابلیت در پرتال خاموش: هیچ محدوده‌ای ثبت نمی‌ماند
            clearLocked(ctx, owner)
            return false
        }
        if (!DeviceState.fineLocation(ctx) || !DeviceState.backgroundLocation(ctx)) {
            clearLocked(ctx, owner)
            return false
        }
        if (!force && version.isNotEmpty() && version == Prefs.registeredVersion(ctx)) {
            Online.update(ctx) // روشن/خاموش شدن «آنلاین در محیط کار» یا اتصال تازه‌ی گوشی
            return true
        }

        // Do not overwrite the only cleanup reference with another generation when OS removal
        // failed. Retain it and let SyncWorker retry; callbacks are already inactive locally.
        if (!clearLocked(ctx, owner)) throw IOException("حذف محدوده‌های قبلی برای ثبت دوباره ناموفق بود.")
        val sites = config.optJSONArray("sites")
        val needed = config.optBoolean("enabled", true) || config.optBoolean("online_tracking", false)
        val ids = if (needed && sites != null) (0 until sites.length()).map { sites.getJSONObject(it).getInt("id") } else emptyList()
        val identity = Prefs.beginGeofenceRegistration(ctx, owner, ids) ?: return false
        if (!needed || sites == null || sites.length() == 0) {
            // ثبت خودکار و «آنلاین در محیط کار» هر دو خاموش، یا سایتی با GPS تنظیم نشده: «ثبت‌شده» با صفر محدوده
            Prefs.setRegistered(ctx, version, 0, DeviceState.engine(ctx))
            return true
        }
        return try {
            if (DeviceState.hasGms(ctx)) {
                val loitering = config.optInt("loitering_ms", 120000)
                val responsiveness = config.optInt("responsiveness_ms", 180000)
                val fences = (0 until sites.length()).map { i ->
                    val s = sites.getJSONObject(i)
                    Geofence.Builder()
                        .setRequestId(identity.requestId(s.getInt("id")))
                        .setCircularRegion(s.getDouble("latitude"), s.getDouble("longitude"), s.getDouble("radius").toFloat())
                        .setExpirationDuration(Geofence.NEVER_EXPIRE)
                        .setTransitionTypes(
                            Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_DWELL or
                                Geofence.GEOFENCE_TRANSITION_EXIT,
                        )
                        .setLoiteringDelay(loitering)
                        .setNotificationResponsiveness(responsiveness)
                        .build()
                }
                val request = GeofencingRequest.Builder()
                    .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER or GeofencingRequest.INITIAL_TRIGGER_DWELL)
                    .addGeofences(fences)
                    .build()
                LocationServices.getGeofencingClient(ctx).addGeofences(request, gmsIntent(ctx, identity)).await()
                Prefs.setRegistered(ctx, version, fences.size, "gms")
            } else {
                val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                for (i in 0 until sites.length()) {
                    val s = sites.getJSONObject(i)
                    val id = s.getInt("id")
                    lm.addProximityAlert(
                        s.getDouble("latitude"), s.getDouble("longitude"), s.getDouble("radius").toFloat(),
                        -1L, platformIntent(ctx, id, identity),
                    )
                }
                Prefs.setRegistered(ctx, version, ids.size, "platform")
            }
            true
        } catch (e: CancellationException) {
            Prefs.deactivateGeofences(ctx, owner)
            Online.update(ctx)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "ثبت محدوده‌ها ناموفق بود", e)
            if (e !is SecurityException) Diag.report(ctx, "GeofenceController.apply", e) // نبود دسترسی، خطای برنامه نیست
            Prefs.deactivateGeofences(ctx, owner)
            Online.update(ctx)
            false
        }
    }
}

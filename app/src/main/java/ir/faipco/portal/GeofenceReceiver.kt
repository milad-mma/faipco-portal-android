package ir.faipco.portal

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Build
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent
import org.json.JSONObject
import java.util.UUID

/**
 * بیدار شدن لحظه‌ی ورود/خروج: رویداد در صف گوشی ذخیره و ارسالش به WorkManager سپرده می‌شود
 * (اگر اینترنت نباشد، بعداً ارسال می‌شود؛ زمانش با کرنومتر گوشی حساب می‌شود، نه ساعت گوشی — Clock).
 * هم‌زمان وضعیت «داخل محدوده» برای «آنلاین در محیط کار» (Online) به‌روز می‌شود. در موتور گوگل، ENTER فقط همین وضعیت
 * را عوض می‌کند (ثبت ورود همچنان بعد از مکث، با DWELL است).
 */
class GeofenceReceiver : BroadcastReceiver() {
    companion object {
        /** اگر DWELL بیش از این بعد از ENTER بیاید، ENTER کهنه است (مثلاً ENTER اولیه‌ی ثبت دوباره) و زمان خودِ DWELL ملاک است. */
        const val ENTER_TO_DWELL_MAX_MS = 3 * 60 * 60 * 1000L
    }

    override fun onReceive(context: Context, intent: Intent) {
        val identity = GeofenceController.identity(intent) ?: return
        var accepted = false
        try {
            // Keep validation, presence/ENTER mutation, and queue ownership in one critical
            // section. Registration cannot switch accounts between these operations.
            accepted = Prefs.withGeofenceIdentity(context, identity) {
                val engine = intent.getStringExtra(GeofenceController.EXTRA_ENGINE) ?: "gms"
                if (engine == "platform") handlePlatform(context, intent, identity) else handleGms(context, intent, identity)
            }
        } catch (e: Exception) {
            Diag.report(context, "GeofenceReceiver", e)
        }
        if (accepted) Work.uploadNow(context, fresh = true) // رویداد تازه: بدون انتظارِ تلاش‌های ناموفق قبلی
    }

    private fun handleGms(ctx: Context, intent: Intent, identity: GeofenceIdentity) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            // موقعیت‌یاب خاموش شد: سرویس گوگل همه‌ی محدوده‌ها را برداشته؛ با روشن شدن دوباره (PROVIDERS_CHANGED یا
            // همگام‌سازی بعدی) دوباره ثبت می‌شوند. «داخل محدوده» عمداً پاک نمی‌شود: خاموش کردن GPS نباید راه فرار از
            // «آنلاین در محیط کار» باشد (ثبت دوباره، وضعیت درست را از نو تعیین می‌کند؛ سقف ۱۶ ساعت در Online)
            if (event.errorCode == GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE) {
                Prefs.setRegistered(ctx, null, 0, null)
                // خروج با GPS خاموش ثبت نمی‌شود؛ پس ENTER نگه‌داشته‌شده (بدون DWELL) دیگر قابل اعتماد نیست
                Prefs.clearEnterElapsed(ctx)
                Work.reportStatusSoon(ctx) // «GPS خاموش» همان لحظه به سرور ← پرتالِ داخل اپ قفل می‌شود
            }
            return
        }
        val transition = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_DWELL -> "dwell"
            Geofence.GEOFENCE_TRANSITION_ENTER -> "enter"
            Geofence.GEOFENCE_TRANSITION_EXIT -> "exit"
            else -> return
        }
        val location = event.triggeringLocation?.takeIf { Clock.elapsed() - it.elapsedRealtimeNanos / 1_000_000 in 0L..120_000L }
        // «خروج» وقتی موقعیت‌یاب خاموش است خروج واقعی نیست (خاموش کردن GPS)؛ ثبت نمی‌شود
        if (transition == "exit" && !DeviceState.locationEnabled(ctx)) return
        for (fence in event.triggeringGeofences.orEmpty()) {
            val siteId = identity.siteId(fence.requestId) ?: continue
            Online.setInside(ctx, identity, siteId, transition != "exit" && clearSite(ctx, siteId, location))
            when (transition) {
                // ENTER همان لحظه‌ی رسیدن به محدوده است؛ ثبت ورود با DWELL انجام می‌شود (تا رد شدن از کنار سایت ورود
                // نشود) ولی DWELL در پس‌زمینه گاهی ده‌ها دقیقه دیر می‌آید (گوگل تا موقعیت تازه‌ای نگیرد «مکث» را
                // تأیید نمی‌کند). لحظه‌ی ENTER نگه داشته می‌شود تا ورود با همان ساعت ثبت شود، نه ساعت DWELL
                "enter" -> {
                    // ثبت دوباره‌ی محدوده‌ها (همگام‌سازی، روشن شدن GPS) با INITIAL_TRIGGER یک ENTER تازه می‌دهد؛ اولین
                    // ENTER (رسیدن واقعی) نگه داشته می‌شود تا وقتی خروج بیاید یا کهنه شود
                    val previous = Prefs.enterElapsed(ctx, siteId)
                    val fresh = previous >= 0 && (Clock.elapsed() - previous) in 0..ENTER_TO_DWELL_MAX_MS
                    if (!fresh) Prefs.setEnterElapsed(ctx, siteId, eventElapsed(location))
                }
                "dwell" -> {
                    val enterAt = Prefs.enterElapsed(ctx, siteId)
                    val age = Clock.elapsed() - enterAt
                    val useEnter = enterAt >= 0 && age in 0..ENTER_TO_DWELL_MAX_MS
                    Prefs.setEnterElapsed(ctx, siteId, null)
                    enqueue(ctx, "dwell", siteId, location, "gms", if (useEnter) enterAt else null)
                }
                else -> {
                    Prefs.setEnterElapsed(ctx, siteId, null)
                    enqueue(ctx, transition, siteId, location, "gms")
                }
            }
        }
    }

    private fun clearSite(ctx: Context, siteId: Int, location: Location?): Boolean {
        val sites = Prefs.geofenceConfig(ctx)?.optJSONArray("sites") ?: return false
        val regions = (0 until sites.length()).map { sites.getJSONObject(it) }
        val site = regions.find { it.getInt("id") == siteId } ?: return false
        fun distance(lat: Double, lon: Double, region: JSONObject): Double {
            val meters = FloatArray(1)
            Location.distanceBetween(lat, lon, region.getDouble("latitude"), region.getDouble("longitude"), meters)
            return meters[0].toDouble()
        }
        val radius = site.getDouble("radius")
        val others = regions.filter { it.getInt("id") != siteId }
        if (location == null || !location.hasAccuracy() || location.accuracy > 150f) {
            return others.none {
                distance(site.getDouble("latitude"), site.getDouble("longitude"), it) <= radius + it.getDouble("radius")
            }
        }
        val here = distance(location.latitude, location.longitude, site)
        if (here > radius + location.accuracy) return false
        return others.none {
            val there = distance(location.latitude, location.longitude, it)
            there <= it.getDouble("radius") && (here > radius || here + location.accuracy >= there)
        }
    }

    /** کرنومتر رویداد: زمان موقعیتِ همراه رویداد اگر تازه باشد، وگرنه همین لحظه. */
    private fun eventElapsed(location: Location?): Long {
        val nowElapsed = Clock.elapsed()
        val locElapsed = location?.elapsedRealtimeNanos?.div(1_000_000)
            ?.takeIf { it in 0..nowElapsed && nowElapsed - it < 10 * 60 * 1000 }
        return locElapsed ?: nowElapsed
    }

    @SuppressLint("MissingPermission")
    private fun handlePlatform(ctx: Context, intent: Intent, identity: GeofenceIdentity) {
        val siteId = intent.getIntExtra(GeofenceController.EXTRA_SITE_ID, -1)
        if (siteId < 0 || !intent.hasExtra(LocationManager.KEY_PROXIMITY_ENTERING)) return
        val entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)
        // موتور داخلی اندروید با خاموش شدن موقعیت‌یاب «خروج» می‌فرستد؛ خروج واقعی نیست و ثبت نمی‌شود
        if (!entering && !DeviceState.locationEnabled(ctx)) return
        val location = runCatching {
            (ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
                .getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
        }.getOrNull()?.takeIf { Clock.elapsed() - it.elapsedRealtimeNanos / 1_000_000 in 0L..120_000L }
        Online.setInside(ctx, identity, siteId, entering && clearSite(ctx, siteId, location))
        enqueue(ctx, if (entering) "enter" else "exit", siteId, location, "platform")
    }

    /** atElapsed: کرنومتر لحظه‌ی واقعی رویداد اگر از قبل معلوم است (ENTER قبل از DWELL)؛ وگرنه از موقعیت/همین لحظه. */
    private fun enqueue(
        ctx: Context, transition: String, siteId: Int, location: Location?, engine: String, atElapsed: Long? = null,
    ) {
        val now = System.currentTimeMillis()
        val nowElapsed = Clock.elapsed()
        // زمان رویداد با کرنومتر (ساعت گوشی فقط پشتیبان): لحظه‌ی ENTER، وگرنه زمان موقعیت اگر تازه باشد، وگرنه همین لحظه
        val elapsed = atElapsed ?: eventElapsed(location)
        val at = now - (nowElapsed - elapsed)
        val json = JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("transition", transition)
            .put("site_id", siteId)
            .put("occurred_at", at)
            .put("engine", engine)
            .put("is_mock", location?.let { isMock(it) } ?: false)
        Clock.stampEvent(ctx, json, elapsed)
        if (location != null) {
            json.put("latitude", location.latitude).put("longitude", location.longitude)
            if (location.hasAccuracy()) json.put("accuracy", location.accuracy.toDouble())
        }
        Prefs.enqueueEvent(ctx, json)
    }

    @Suppress("DEPRECATION")
    private fun isMock(location: Location): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) location.isMock else location.isFromMockProvider
}

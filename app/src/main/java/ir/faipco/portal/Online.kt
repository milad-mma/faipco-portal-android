package ir.faipco.portal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.util.UUID

/**
 * «آنلاین در محیط کار» (قانون عدم استفاده از اینترنت در محیط کار؛ docs/android-app.md):
 * هر وقت گوشی داخل محدوده‌ی یک سایت است (از رویدادهای Geofencing، Prefs.insideSites)، حتی با اپ بسته:
 * - از اندروید خواسته می‌شود هر وقت گوشی به اینترنت وصل شد اپ را بیدار کند (registerNetworkCallback با PendingIntent؛
 *   سرویس دائمی و اعلان ثابت لازم نیست) ← ثبت «online» با نوع شبکه (وای‌فای / اینترنت همراه).
 * - تا وقتی وصل است، WatchWorker حدود هر ۱۵ دقیقه «alive» ثبت می‌کند (کمترین فاصله‌ی مجاز WorkManager).
 * - با خروج از محدوده، درخواست برداشته می‌شود؛ بیرون از محیط کار هیچ چیزی ثبت نمی‌شود.
 * اندروید «قطع شدن» را بدون باز بودن اپ خبر نمی‌دهد ← پایان آنلاین بودن در گزارش، آخرین «alive» است.
 * زمان‌ها با کرنومتر گوشی (Clock) فرستاده می‌شوند؛ چون گوشی همان لحظه آنلاین است، ارسال هم همان لحظه انجام می‌شود.
 * فعال فقط اگر سرور online_tracking را روشن گفته باشد (پیکربندی محدوده‌ها) و گوشی به حساب متصل باشد.
 */
object Online {
    private const val TAG = "FaipcoOnline"
    private const val REQUEST_CODE = 9100
    // تغییرات پشت سر هم شبکه (مثلاً عوض شدن دکل) در این فاصله یک «online» حساب می‌شوند
    private const val ONLINE_THROTTLE_MS = 60_000L
    // «alive» حداکثر هر ۱۰ دقیقه (هر بار ساخته شدن پروسه‌ی اپ هم WatchWorker را اجرا می‌کند)
    private const val ALIVE_THROTTLE_MS = 10 * 60_000L
    private const val INSIDE_MAX_AGE_MS = 16 * 60 * 60_000L

    private fun mutableFlag() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    private fun pendingIntent(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, REQUEST_CODE, Intent(ctx, ConnectivityReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag(),
        )

    fun enabled(ctx: Context): Boolean =
        Prefs.geofenceIdentity(ctx) != null &&
            Prefs.geofenceConfig(ctx)?.optBoolean("online_tracking", false) == true &&
            DeviceState.fineLocation(ctx) && DeviceState.backgroundLocation(ctx)

    /** بعد از هر تغییر «داخل محدوده بودن» یا پیکربندی: شروع یا توقف مراقبت. */
    fun update(ctx: Context) {
        Prefs.withMonitoringState(ctx) { updateCurrent(ctx) }
    }

    private fun updateCurrent(ctx: Context) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching { cm.unregisterNetworkCallback(pendingIntent(ctx)) }
        if (!enabled(ctx) || Prefs.insideSites(ctx).isEmpty()) return
        try {
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            cm.registerNetworkCallback(request, pendingIntent(ctx))
        } catch (e: Exception) {
            Log.w(TAG, "ثبت مراقبت شبکه ناموفق بود", e)
            Diag.report(ctx, "Online.update", e)
        }
        record(ctx, "online") // همین الان هم آنلاین است؟
    }

    /**
     * نوع شبکه اگر گوشی به اینترنت وصل است؛ وگرنه null. network: شبکه‌ای که اندروید در Intent فرستاده (در Doze یا
     * محدودیت داده‌ی پس‌زمینه activeNetwork برای اپ null است، ولی getNetworkCapabilities جواب می‌دهد).
     */
    fun currentNetwork(ctx: Context, network: Network? = null): String? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = network ?: cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(net) ?: return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }
    }

    /** اگر داخل محدوده و آنلاین است، یک گزارش (online / alive) در صف می‌گذارد و ارسال را شروع می‌کند. */
    fun record(ctx: Context, kind: String, network: Network? = null) {
        val identity = Prefs.geofenceIdentity(ctx) ?: return
        Prefs.withGeofenceIdentity(ctx, identity) { recordCurrent(ctx, kind, network) }
    }

    private fun recordCurrent(ctx: Context, kind: String, network: Network?) {
        if (!enabled(ctx) || !DeviceState.locationEnabled(ctx)) return
        // «داخل محدوده» که ۱۶ ساعت با رویداد تازه‌ای تأیید نشده (مثلاً GPS خاموش ماند و خروج ثبت نشد) کهنه است
        val since = Prefs.insideSinceElapsed(ctx)
        if (since < 0 || Clock.elapsed() - since > INSIDE_MAX_AGE_MS) return
        val site = Prefs.insideSites(ctx).singleOrNull() ?: return
        val type = currentNetwork(ctx, network) ?: return
        val now = Clock.elapsed()
        if (kind == "online") {
            val last = Prefs.lastOnlineElapsed(ctx)
            if (last in 0..now && now - last < ONLINE_THROTTLE_MS) return
            Prefs.setLastOnlineElapsed(ctx, now)
        } else {
            val last = Prefs.lastAliveElapsed(ctx)
            if (last in 0..now && now - last < ALIVE_THROTTLE_MS) return
            Prefs.setLastAliveElapsed(ctx, now)
        }
        val json = JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("kind", kind)
            .put("site_id", site)
            .put("network", type)
            .put("occurred_at", System.currentTimeMillis())
        Prefs.enqueueOnline(ctx, Clock.stampEvent(ctx, json, now))
        Work.uploadOnlineNow(ctx)
    }

    /** ورود/خروج محدوده: وضعیت «داخل کدام سایت‌ها» به‌روز و مراقبت شروع/متوقف می‌شود. */
    fun setInside(ctx: Context, identity: GeofenceIdentity, siteId: Int, inside: Boolean) {
        Prefs.withGeofenceIdentity(ctx, identity) { setInsideCurrent(ctx, siteId, inside) }
    }

    private fun setInsideCurrent(ctx: Context, siteId: Int, inside: Boolean) {
        if (inside) Prefs.setInsideSinceElapsed(ctx, Clock.elapsed()) // هر ورود/حضور، تأیید تازه
        val current = Prefs.insideSites(ctx)
        val next = if (inside) current + siteId else current - siteId
        if (next == current) return
        Prefs.setInsideSites(ctx, next)
        update(ctx)
    }
}

/** اندروید هنگام وصل شدن گوشی به اینترنت (فقط وقتی داخل محدوده‌ایم ثبت شده است) این را صدا می‌زند. */
class ConnectivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            if (Prefs.insideSites(context).isEmpty()) {
                Online.update(context) // دیگر داخل محدوده نیستیم: مراقبت برداشته می‌شود
                return
            }
            @Suppress("DEPRECATION")
            val network: Network? = intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK)
            Online.record(context, "online", network)
            Prefs.session(context)?.let { session ->
                if (Prefs.queue(context, session).length() > 0) Work.uploadNow(context, fresh = true)
            }
        } catch (e: Exception) {
            Diag.report(context, "ConnectivityReceiver", e)
        }
    }
}

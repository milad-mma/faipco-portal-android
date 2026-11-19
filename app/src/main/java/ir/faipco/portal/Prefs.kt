package ir.faipco.portal

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import android.util.Base64
import java.security.SecureRandom
import java.util.UUID

/**
 * حافظه‌ی اپ:
 * - توکن دستگاه در EncryptedSharedPreferences (رمزشده با Android Keystore).
 * - شناسه‌ی نصب، تنظیمات محدوده‌ها و صف رویدادهای ارسال‌نشده در SharedPreferences معمولی.
 */
object Prefs {
    private const val PLAIN = "faipco"
    private const val SECURE = "faipco_secure"

    private fun plain(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PLAIN, Context.MODE_PRIVATE)

    @Volatile private var secureCache: SharedPreferences? = null

    private fun secure(ctx: Context): SharedPreferences = secureCache ?: synchronized(this) {
        secureCache ?: createSecure(ctx)
    }

    /** ساخت حافظه‌ی رمزشده (یک‌بار، داخل قفل؛ ساخت هم‌زمان کلید در چند رشته در بعضی گوشی‌ها خطا می‌دهد). */
    private fun createSecure(ctx: Context): SharedPreferences {
        val prefs = try {
            val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                ctx, SECURE, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (e: Exception) {
            // Keystore خراب (بعضی گوشی‌ها بعد از بازیابی): حافظه‌ی معمولی؛ کاربر در بدترین حالت دوباره فعال‌سازی می‌کند
            ctx.getSharedPreferences(SECURE + "_fallback", Context.MODE_PRIVATE)
        }
        secureCache = prefs
        return prefs
    }

    fun deviceUid(ctx: Context): String {
        val p = plain(ctx)
        return p.getString("device_uid", null) ?: UUID.randomUUID().toString().also { p.edit().putString("device_uid", it).apply() }
    }

    fun deviceToken(ctx: Context): String? = secure(ctx).getString("device_token", null)

    fun setDeviceToken(ctx: Context, token: String?) {
        secure(ctx).edit().apply { if (token == null) remove("device_token") else putString("device_token", token) }.apply()
    }

    // ---------- کلید اصلی قابلیت اپ اندروید در پرتال («تنظیمات سامانه ← قابلیت اپ اندروید»)

    /**
     * آخرین وضعیت شناخته‌شده‌ی کلید قابلیت (پیش‌فرض روشن). خاموش ← اپ فقط پرتال را باز می‌کند: دسترسی نمی‌خواهد،
     * محدوده ثبت نمی‌کند و چیزی گزارش نمی‌دهد (سرور هم همه‌ی Endpointهای /mobile را 404 می‌دهد).
     */
    fun featureEnabled(ctx: Context): Boolean = plain(ctx).getBoolean("feature_enabled", true)

    fun setFeatureEnabled(ctx: Context, enabled: Boolean) {
        plain(ctx).edit().putBoolean("feature_enabled", enabled).apply()
    }

    // ---------- راه‌اندازی اولیه و اتصال خودکار

    /** صفحه‌ی دسترسی‌های اولین اجرا یک‌بار نمایش داده شده است. */
    fun onboarded(ctx: Context): Boolean = plain(ctx).getBoolean("onboarded", false)

    fun setOnboarded(ctx: Context) {
        plain(ctx).edit().putBoolean("onboarded", true).apply()
    }

    /**
     * کد تصادفی تازه برای اتصال خودکار (با هر باز شدن اپ): در آدرس پرتال (#link=...) فرستاده می‌شود؛ پرتال بعد از
     * ورود کاربر آن را به حساب او وصل می‌کند و LinkWorker با همین کد توکن دستگاه می‌گیرد.
     */
    fun newLinkNonce(ctx: Context): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val nonce = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        secure(ctx).edit().putString("link_nonce", nonce).putLong("link_created", System.currentTimeMillis()).apply()
        return nonce
    }

    /** (کد، زمان ساخت) یا null. */
    fun linkNonce(ctx: Context): Pair<String, Long>? {
        val s = secure(ctx)
        val nonce = s.getString("link_nonce", null) ?: return null
        return nonce to s.getLong("link_created", 0L)
    }

    fun clearLinkNonce(ctx: Context) {
        secure(ctx).edit().remove("link_nonce").remove("link_created").apply()
    }

    /** آخرین پیکربندی محدوده‌ها از سرور (JSON) و وضعیت ثبت در سیستم‌عامل. */
    fun geofenceConfig(ctx: Context): JSONObject? = plain(ctx).getString("geofence_config", null)?.let { JSONObject(it) }

    fun setGeofenceConfig(ctx: Context, json: JSONObject?) {
        plain(ctx).edit().putString("geofence_config", json?.toString()).apply()
    }

    fun registeredVersion(ctx: Context): String? = plain(ctx).getString("registered_version", null)

    fun setRegistered(ctx: Context, version: String?, count: Int, engine: String?) {
        plain(ctx).edit().putString("registered_version", version).putInt("registered_count", count)
            .putString("registered_engine", engine).apply()
    }

    fun registeredCount(ctx: Context): Int = plain(ctx).getInt("registered_count", 0)
    fun registeredEngine(ctx: Context): String? = plain(ctx).getString("registered_engine", null)

    fun registeredSiteIds(ctx: Context): List<Int> =
        (plain(ctx).getString("registered_sites", null) ?: "").split(",").mapNotNull { it.toIntOrNull() }

    fun setRegisteredSiteIds(ctx: Context, ids: List<Int>) {
        plain(ctx).edit().putString("registered_sites", ids.joinToString(",")).apply()
    }

    // ---------- صف‌ها (تا ارسال موفق در گوشی می‌مانند): ورود/خروج (event_queue) و «آنلاین در محیط کار» (online_queue)

    private val queueLock = Any()
    private const val EVENT_QUEUE = "event_queue"
    private const val ONLINE_QUEUE = "online_queue"
    private const val DIAG_QUEUE = "diag_queue"

    private fun enqueue(ctx: Context, key: String, event: JSONObject, cap: Int = 200, sync: Boolean = false) =
        synchronized(queueLock) {
            val arr = readQueue(ctx, key)
            arr.put(event)
            // سقف تعداد؛ قدیمی‌ترها حذف می‌شوند
            val trimmed = JSONArray()
            val start = maxOf(0, arr.length() - cap)
            for (i in start until arr.length()) trimmed.put(arr.getJSONObject(i))
            val editor = plain(ctx).edit().putString(key, trimmed.toString())
            if (sync) editor.commit() else editor.apply() // کرش: پیش از بسته شدن پروسه حتماً نوشته شود
        }

    private fun readQueue(ctx: Context, key: String): JSONArray = synchronized(queueLock) {
        JSONArray(plain(ctx).getString(key, null) ?: "[]")
    }

    private fun remove(ctx: Context, key: String, ids: Set<String>) = synchronized(queueLock) {
        val arr = readQueue(ctx, key)
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            if (e.optString("id") !in ids) kept.put(e)
        }
        plain(ctx).edit().putString(key, kept.toString()).apply()
    }

    fun enqueueEvent(ctx: Context, event: JSONObject) = enqueue(ctx, EVENT_QUEUE, event)
    fun queue(ctx: Context): JSONArray = readQueue(ctx, EVENT_QUEUE)
    fun removeEvents(ctx: Context, ids: Set<String>) = remove(ctx, EVENT_QUEUE, ids)

    fun enqueueOnline(ctx: Context, event: JSONObject) = enqueue(ctx, ONLINE_QUEUE, event)
    fun onlineQueue(ctx: Context): JSONArray = readQueue(ctx, ONLINE_QUEUE)
    fun removeOnline(ctx: Context, ids: Set<String>) = remove(ctx, ONLINE_QUEUE, ids)

    fun enqueueDiag(ctx: Context, event: JSONObject, sync: Boolean = false) = enqueue(ctx, DIAG_QUEUE, event, 50, sync)
    fun diagQueue(ctx: Context): JSONArray = readQueue(ctx, DIAG_QUEUE)
    fun removeDiag(ctx: Context, ids: Set<String>) = remove(ctx, DIAG_QUEUE, ids)

    // ---------- لحظه‌ی «ورود» (ENTER) هر سایت در موتور گوگل، تا «حضور» (DWELL) که دیرتر می‌آید با همان زمان ثبت شود

    /**
     * کرنومتر لحظه‌ی ENTER سایت (یا -1). فقط در همان روشن شدن گوشی معتبر است: شماره‌ی روشن شدن کنارش ذخیره می‌شود و
     * اگر فرق کند (ری‌استارت؛ کرنومتر از صفر شروع شده) -1 برمی‌گردد.
     */
    fun enterElapsed(ctx: Context, siteId: Int): Long {
        val p = plain(ctx)
        val boot = Clock.bootCount(ctx) ?: -1
        if (p.getInt("enter_boot_$siteId", -1) != boot) return -1L
        return p.getLong("enter_elapsed_$siteId", -1L)
    }

    fun setEnterElapsed(ctx: Context, siteId: Int, value: Long?) {
        val e = plain(ctx).edit()
        if (value == null) {
            e.remove("enter_elapsed_$siteId").remove("enter_boot_$siteId")
        } else {
            e.putLong("enter_elapsed_$siteId", value).putInt("enter_boot_$siteId", Clock.bootCount(ctx) ?: -1)
        }
        e.apply()
    }

    /** آیا برای حضور فعلی در این سایت اعلان ورود (آفلاین) داده شده؟ با خروج پاک می‌شود. */
    fun insideNotified(ctx: Context, siteId: Int): Boolean = plain(ctx).getBoolean("inside_notified_$siteId", false)

    fun setInsideNotified(ctx: Context, siteId: Int, value: Boolean) {
        plain(ctx).edit().putBoolean("inside_notified_$siteId", value).apply()
    }

    /** همه‌ی ENTERهای نگه‌داشته‌شده پاک می‌شوند (وقتی محدوده‌ها برداشته می‌شوند یا «داخل محدوده» از نو شروع می‌شود). */
    fun clearEnterElapsed(ctx: Context) {
        val p = plain(ctx)
        val e = p.edit()
        p.all.keys
            .filter { it.startsWith("enter_elapsed_") || it.startsWith("enter_boot_") || it.startsWith("inside_notified_") }
            .forEach { e.remove(it) }
        e.apply()
    }

    // ---------- داخل کدام محدوده‌ها هستیم (از رویدادهای ورود/خروج Geofencing)

    fun insideSites(ctx: Context): Set<Int> =
        (plain(ctx).getString("inside_sites", null) ?: "").split(",").mapNotNull { it.toIntOrNull() }.toSet()

    fun setInsideSites(ctx: Context, ids: Set<Int>) {
        plain(ctx).edit().putString("inside_sites", ids.joinToString(",")).apply()
        // «داخل محدوده» از نو شروع شد (برداشتن محدوده‌ها، خاموش شدن GPS با خروج دیرتر، ...): ENTER کهنه نباید ساعت ورود
        // بعدی شود (رسیدن ۷:۰۰، رفتن با GPS خاموش، برگشتن ۹:۳۰ ← ورود باید ۹:۳۰ باشد)
        if (ids.isEmpty()) clearEnterElapsed(ctx)
    }

    /** کرنومتر آخرین تأیید «داخل محدوده» (رویداد ورود/حضور)؛ بعد از ری‌استارت گوشی معتبر نیست (پاک می‌شود). */
    fun insideSinceElapsed(ctx: Context): Long = plain(ctx).getLong("inside_since_elapsed", -1L)

    fun setInsideSinceElapsed(ctx: Context, value: Long) {
        plain(ctx).edit().putLong("inside_since_elapsed", value).apply()
    }

    /** کرنومتر (elapsedRealtime) آخرین ثبت «آنلاین شد»؛ برای جلوگیری از ثبت‌های پشت سر هم با هر تغییر شبکه. */
    fun lastOnlineElapsed(ctx: Context): Long = plain(ctx).getLong("last_online_elapsed", -1L)

    fun setLastOnlineElapsed(ctx: Context, value: Long) {
        plain(ctx).edit().putLong("last_online_elapsed", value).apply()
    }

    fun lastAliveElapsed(ctx: Context): Long = plain(ctx).getLong("last_alive_elapsed", -1L)

    fun setLastAliveElapsed(ctx: Context, value: Long) {
        plain(ctx).edit().putLong("last_alive_elapsed", value).apply()
    }

    /**
     * آیا گوشی از آخرین اجرای اپ خاموش/روشن شده؟ (شماره‌ی روشن شدن یا عقب رفتن کرنومتر). WorkManager کارها را بعد از
     * ری‌استارت هم اجرا می‌کند، گاهی پیش از BOOT_COMPLETED یا وقتی گوشی «اجرای خودکار» را بسته است؛ در این حالت
     * «داخل محدوده» و نسخه‌ی ثبت‌شده‌ی محدوده‌ها کهنه‌اند و پاک می‌شوند تا دوباره ثبت شوند.
     */
    fun rebootedSinceLastSeen(ctx: Context): Boolean {
        val p = plain(ctx)
        val boot = Clock.bootCount(ctx) ?: -1
        val now = Clock.elapsed()
        val lastBoot = p.getInt("seen_boot", -2)
        val lastElapsed = p.getLong("seen_elapsed", -1L)
        val rebooted = (boot >= 0 && lastBoot != -2 && boot != lastBoot) || (lastElapsed >= 0 && now < lastElapsed)
        val e = p.edit().putInt("seen_boot", boot).putLong("seen_elapsed", now)
        if (rebooted) {
            e.putString("inside_sites", "").putString("registered_version", null).putLong("inside_since_elapsed", -1L)
            p.all.keys.filter { it.startsWith("enter_elapsed_") || it.startsWith("enter_boot_") }.forEach { e.remove(it) }
        }
        e.apply()
        return rebooted
    }

    /** آخرین وضعیت گزارش‌شده به سرور (JSON)؛ وضعیت فقط وقتی عوض شده باشد دوباره فرستاده می‌شود. */
    fun lastStatusSent(ctx: Context): String? = plain(ctx).getString("last_status_sent", null)

    fun setLastStatusSent(ctx: Context, value: String?) {
        plain(ctx).edit().putString("last_status_sent", value).apply()
    }
}

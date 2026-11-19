package ir.faipco.portal

import android.content.Context
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.util.UUID

/**
 * گزارش خطاهای بخش بومی اپ به «گزارش خطاهای» پرتال (POST /mobile/device/errors). فقط وقتی قابلیت اپ در پرتال روشن
 * است و گوشی به حساب متصل است. خطا اول در صف گوشی می‌ماند و با اینترنت فرستاده می‌شود (حداکثر ۵۰ مورد در صف؛
 * خطای یکسان در هر ۱۰ دقیقه یک‌بار). کرش اپ هم پیش از بسته شدن پروسه همین‌جا ذخیره می‌شود.
 */
object Diag {
    private const val TAG = "FaipcoDiag"
    private const val DEDUPE_MS = 10 * 60_000L
    private val lastSent = mutableMapOf<String, Long>()

    fun report(ctx: Context, where: String, error: Throwable?, message: String? = null, crash: Boolean = false) {
        try {
            if (!Prefs.featureEnabled(ctx) || Prefs.deviceToken(ctx) == null) return
            val text = (message ?: error?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "خطای نامشخص").take(2000)
            val key = "$where|$text"
            val now = Clock.elapsed()
            synchronized(lastSent) {
                val last = lastSent[key]
                if (last != null && now - last in 0 until DEDUPE_MS) return
                lastSent[key] = now
            }
            val json = JSONObject()
                .put("id", UUID.randomUUID().toString())
                .put("where", where.take(120))
                .put("message", text)
                .put("stack", error?.let { Log.getStackTraceString(it).take(12000) } ?: JSONObject.NULL)
                .put("app_version", BuildConfig.VERSION_NAME)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("occurred_at", System.currentTimeMillis())
            Prefs.enqueueDiag(ctx, json, sync = crash)
            if (!crash) Work.uploadDiagNow(ctx)
        } catch (e: Exception) {
            Log.w(TAG, "ثبت خطا ناموفق بود", e)
        }
    }

    /** کرش‌های اپ (یک‌بار در FaipcoApp)؛ بعد از ذخیره، رفتار پیش‌فرض اندروید (بستن اپ) ادامه پیدا می‌کند. */
    fun installCrashHandler(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                report(ctx, "crash:${thread.name}", error, crash = true)
            } catch (_: Throwable) {
                // مثلاً کمبود حافظه هنگام ساختن گزارش؛ مهم این است که بستن عادی اپ زیر پایین حتماً اجرا شود
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
    }
}

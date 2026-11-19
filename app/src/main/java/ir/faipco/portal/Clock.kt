package ir.faipco.portal

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONObject

/**
 * زمان ضددستکاری: به‌جای ساعت گوشی (که کاربر می‌تواند عقب/جلو بکشد) «کرنومتر» گوشی فرستاده می‌شود.
 *
 * SystemClock.elapsedRealtime از لحظه‌ی روشن شدن گوشی می‌شمارد و با تغییر ساعت، تاریخ یا منطقه‌ی زمانی عوض نمی‌شود.
 * هر رویداد کرنومترِ لحظه‌ی خودش را دارد و هر ارسال کرنومترِ لحظه‌ی ارسال را؛ سرور زمان رویداد را با ساعت خودش
 * حساب می‌کند: «زمان رسیدن − (کرنومتر ارسال − کرنومتر رویداد)». شماره‌ی روشن شدن گوشی (BOOT_COUNT، اندروید ۷ به بالا)
 * نشان می‌دهد گوشی در این فاصله خاموش/روشن نشده؛ اگر شده باشد سرور رویداد را «زمان نامطمئن» ثبت می‌کند.
 * occurred_at (ساعت گوشی) فقط پشتیبان همان حالت است.
 */
object Clock {
    fun elapsed(): Long = SystemClock.elapsedRealtime()

    fun bootCount(ctx: Context): Int? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT) }.getOrNull()
        } else null

    /** کرنومتر و شماره‌ی روشن شدن لحظه‌ی رویداد را به JSON رویداد اضافه می‌کند. */
    fun stampEvent(ctx: Context, json: JSONObject, elapsedMs: Long = elapsed()): JSONObject {
        json.put("elapsed_ms", elapsedMs)
        bootCount(ctx)?.let { json.put("boot_count", it) }
        return json
    }

    /** کرنومتر و شماره‌ی روشن شدن لحظه‌ی ارسال را به بدنه‌ی درخواست اضافه می‌کند (درست پیش از ارسال). */
    fun stampBatch(ctx: Context, body: JSONObject): JSONObject {
        body.put("now_elapsed_ms", elapsed())
        bootCount(ctx)?.let { body.put("boot_count", it) }
        return body
    }
}

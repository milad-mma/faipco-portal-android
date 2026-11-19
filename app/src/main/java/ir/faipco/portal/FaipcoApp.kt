package ir.faipco.portal

import android.app.Application

/**
 * راه‌اندازی اولیه: حذف کانال قدیمی تردد و زمان‌بندی کارهای دوره‌ای (گزارش روزانه، بررسی ۱۵ دقیقه‌ای).
 * هر بار که پروسه‌ی اپ دوباره ساخته می‌شود (مثلاً بعد از اینکه اندروید به‌خاطر گرفتن یک دسترسی آن را بست)، وضعیت
 * اگر عوض شده همان لحظه گزارش می‌شود.
 */
class FaipcoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diag.installCrashHandler(this) // کرش اپ ← «گزارش خطاها»ی پرتال (فقط با قابلیت اپ روشن)
        Notifier.retireAttendanceChannel(this)
        // ری‌استارت گوشی بدون BOOT_COMPLETED (یا پیش از آن): «داخل محدوده» کهنه پاک و محدوده‌ها دوباره ثبت می‌شوند
        if (Prefs.rebootedSinceLastSeen(this) && Prefs.deviceToken(this) != null) Work.syncNow(this, forceRegister = true)
        Work.schedulePeriodic(this)
        Work.resumeLinking(this)
        Work.reportStatusSoon(this)
        Prefs.session(this)?.let { session ->
            if (Prefs.diagQueue(this, session).length() > 0) Work.uploadDiagNow(this)
        }
    }
}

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
        AppStartup.start(this)
        NativeInbox.start(this)
    }
}

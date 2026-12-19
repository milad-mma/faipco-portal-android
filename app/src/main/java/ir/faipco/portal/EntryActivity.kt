package ir.faipco.portal

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * ورود اپ (آیکون و لینک‌های پرتال): هر بار دسترسی‌های لازم بررسی می‌شود (DeviceState.requiredGranted).
 * هر دسترسی براساس PermissionPolicy فعلی مستقل بررسی می‌شود؛ پیش‌فرض فعلی فقط اعلان را الزامی می‌کند.
 * کامل ← پرتال (MainLauncherActivity، با همان آدرس لینک اگر از لینک آمده باشد)؛ ناقص ← صفحه‌ی دسترسی‌های الزامی.
 * بدون رابط کاربری؛ بلافاصله بسته می‌شود. این تصمیم فقط مسیر ورود بومی را کنترل می‌کند.
 */
class EntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // کلید اصلی و سیاست دسترسی در پس‌زمینه تازه می‌شوند؛ تصمیم این ورود از آخرین سیاست ذخیره‌شده است.
        // SetupActivity نیز از همان مسیر مشترک تازه‌سازی استفاده می‌کند. پرتال فعلی فقط پیش‌فرض‌ها را فعال می‌کند.
        NotificationClicks.retry(this)
        Work.checkFeatureNow(this)
        // اعلان های پرتال مستقل از کلید کلی حضور و غیاب هستند. اگر اندروید ۱۳+
        // هنوز اجازه نگرفته، اولین ورود از صفحه بومی درخواست یک باره عبور می کند.
        // این بررسی فقط تنظیمات عمومی را می خواند و ورود قبلی Chrome را تغییر نمی دهد.
        val firstNotificationPrompt = NotificationOnboarding.shouldPrompt(this)
        val target = if (!firstNotificationPrompt &&
            (!Prefs.featureEnabled(this) || DeviceState.requiredGranted(this))) {
            Prefs.setOnboarded(this)
            // FLAG_ACTIVITY_NEW_TASK لازم است: بدون آن LauncherActivity خودش را در task جدید دوباره اجرا می‌کند و
            // نسخه‌ی دوم چون نسخه‌ی اول هنوز از بین نرفته (و آدرسی همراه ندارد) فوراً بسته می‌شود ← اپ باز نمی‌شد
            Intent(this, MainLauncherActivity::class.java).setData(intent?.data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(this, SetupActivity::class.java)
                .putExtra(SetupActivity.EXTRA_ONBOARDING, true)
                .putExtra(SetupActivity.EXTRA_AUTO_REQUEST_NOTIFICATIONS, firstNotificationPrompt)
                .putExtra(SetupActivity.EXTRA_TARGET_URI, intent?.data?.toString())
        }
        startActivity(target)
        finish()
    }
}

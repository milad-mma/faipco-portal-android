package ir.faipco.portal

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * ورود اپ (آیکون و لینک‌های پرتال): هر بار دسترسی‌های لازم بررسی می‌شود (DeviceState.requiredGranted).
 * کامل ← پرتال (MainLauncherActivity، با همان آدرس لینک اگر از لینک آمده باشد)؛ ناقص ← صفحه‌ی دسترسی‌ها
 * (SetupActivity در حالت الزامی) و تا کامل نشود پرتال باز نمی‌شود. بدون رابط کاربری؛ بلافاصله بسته می‌شود.
 */
class EntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // وضعیت کلید قابلیت در پس‌زمینه تازه می‌شود (برای ورود بعدی؛ SetupActivity خودش همان لحظه هم می‌پرسد)
        Work.checkFeatureNow(this)
        // قابلیت اپ اندروید در پرتال خاموش است ← دسترسی‌ای لازم نیست، مستقیم پرتال
        val target = if (!Prefs.featureEnabled(this) || DeviceState.requiredGranted(this)) {
            Prefs.setOnboarded(this)
            // FLAG_ACTIVITY_NEW_TASK لازم است: بدون آن LauncherActivity خودش را در task جدید دوباره اجرا می‌کند و
            // نسخه‌ی دوم چون نسخه‌ی اول هنوز از بین نرفته (و آدرسی همراه ندارد) فوراً بسته می‌شود ← اپ باز نمی‌شد
            Intent(this, MainLauncherActivity::class.java).setData(intent?.data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(this, SetupActivity::class.java)
                .putExtra(SetupActivity.EXTRA_ONBOARDING, true)
                .putExtra(SetupActivity.EXTRA_TARGET_URI, intent?.data?.toString())
        }
        startActivity(target)
        finish()
    }
}

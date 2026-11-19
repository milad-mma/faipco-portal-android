package ir.faipco.portal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.LocationManager

/**
 * بعد از روشن شدن گوشی یا نصب نسخه‌ی جدید، محدوده‌ها دوباره ثبت می‌شوند (سیستم‌عامل آن‌ها را پاک کرده است).
 * روشن شدن دوباره‌ی موقعیت‌یاب (PROVIDERS_CHANGED، از محدودیت broadcast معاف): محدوده‌ها اگر پاک شده‌اند دوباره ثبت
 * و وضعیت (GPS روشن/خاموش) همان لحظه گزارش می‌شود.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
            if (Prefs.deviceToken(context) == null) return
            if (DeviceState.locationEnabled(context) && Prefs.registeredVersion(context) == null) {
                Work.syncNow(context, forceRegister = true)
            } else {
                Work.reportStatusSoon(context)
            }
            return
        }
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // سیستم محدوده‌ها و مراقبت شبکه را پاک کرده؛ «داخل محدوده» هم با ثبت دوباره (INITIAL_TRIGGER) معلوم می‌شود
            Prefs.setInsideSites(context, emptySet())
            if (Prefs.deviceToken(context) != null) Work.syncNow(context, forceRegister = true)
        }
    }
}

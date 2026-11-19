package ir.faipco.portal

import android.net.Uri
import android.os.Bundle
import com.google.androidbrowserhelper.trusted.LauncherActivity

/**
 * پرتال را در TWA (Chrome تمام‌صفحه) باز می‌کند. پارامتر source=android-app به آدرس اضافه می‌شود تا پرتال بداند
 * داخل اپ است، و یک کد تصادفی تازه در بخش # آدرس (#link=...) برای اتصال خودکار گوشی به حساب: پرتال بعد از ورود
 * کاربر آن را وصل می‌کند و LinkWorker در پس‌زمینه توکن دستگاه را می‌گیرد؛ کاربر هیچ کاری انجام نمی‌دهد.
 * ورود اصلی اپ EntryActivity است (اولین اجرا: صفحه‌ی دسترسی‌ها).
 */
class MainLauncherActivity : LauncherActivity() {
    private var launchingUrl: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        if (Prefs.deviceToken(this) != null) Work.syncNow(this, forceRegister = false)
    }

    override fun getLaunchingUrl(): Uri {
        launchingUrl?.let { return it }
        // ABH may finish/restart an Activity without launching a browser. Only a real URL
        // launch may replace the nonce already delivered to the current browser window.
        val pending = Prefs.beginLink(this)
        val url = Uri.parse(PortalLaunchUrl.build(
            super.getLaunchingUrl().toString(), BuildConfig.PORTAL_URL, pending.nonce,
        ))
        launchingUrl = url
        Work.startLinking(this, pending.id)
        return url
    }
}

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
    override fun onCreate(savedInstanceState: Bundle?) {
        // پیش از super، چون getLaunchingUrl در همان super.onCreate خوانده می‌شود؛ فقط در اجرای تازه (نه بازسازی)
        if (savedInstanceState == null) Prefs.newLinkNonce(this)
        super.onCreate(savedInstanceState)
        // LauncherActivity در بعضی حالت‌ها (بازسازی، اجرای دوباره در task جدید) بدون باز کردن پرتال بسته می‌شود
        if (isFinishing) return
        val linked = Prefs.deviceToken(this) != null
        // گوشی متصل نیست: ۱۵ دقیقه فرصت ورود؛ متصل است: ۵ دقیقه (برای وقتی که کاربر با حساب دیگری وارد شود)
        Work.startLinking(this, if (linked) 5 else 15)
        if (linked) Work.syncNow(this, forceRegister = false)
    }

    override fun getLaunchingUrl(): Uri {
        val base = super.getLaunchingUrl()
        val builder = base.buildUpon()
        if (base.getQueryParameter("source") == null) builder.appendQueryParameter("source", "android-app")
        // بخش # آدرس‌های ورودی (لینک مستقیم به صفحه‌ای از پرتال) دست نمی‌خورد
        if (base.fragment.isNullOrEmpty()) Prefs.linkNonce(this)?.let { builder.fragment("link=" + it.first) }
        return builder.build()
    }
}

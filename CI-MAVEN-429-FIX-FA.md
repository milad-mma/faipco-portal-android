# رفع خطای HTTP 429 تست‌های GitHub Actions — FAIPCO Android

## علت دقیق خطا (بر اساس `android-failed-tests-4.zip`)

در اجرای ارسالی، ۱۳۹ تست وجود داشت؛ ۳۱ تست موفق و ۱۰۸ تست ناموفق شدند. علت **تمام ۱۰۸ مورد**، استثنای مشترکِ آماده‌سازی Robolectric بود:

```text
java.lang.AssertionError: Failed to fetch maven artifact
org.robolectric:android-all-instrumented:15-robolectric-12650502-i7
Caused by: java.io.IOException: Server returned HTTP response code: 429
URL: https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented/15-robolectric-12650502-i7/...
```

بنابراین در این اجرا نمی‌توان درباره موفق یا ناموفق بودن واقعیِ منطق این ۱۰۸ تست نتیجه گرفت؛ آن‌ها به خاطر نرسیدن فایل موردنیاز محیط تست شکست خورده‌اند. `429` محدودیت تعداد درخواست از سمت مخزن Maven بوده است.

## چه چیزهایی تغییر کرد؟

### ۱. `app/build.gradle.kts`

برای همهٔ تست‌های واحد، ویژگی `robolectric.dependency.repo.url` روی آینهٔ عمومی Maven Central گوگل تنظیم شده است:

`https://maven-central.storage-download.googleapis.com/maven2/`

در صورت نیاز به مسیر جایگزین، می‌توان تست‌ها را با این گزینه اجرا کرد:

```bash
gradle --no-daemon :app:testDebugUnitTest -ProbolectricRuntimeRepositoryUrl=https://repo.maven.apache.org/maven2
```

این تغییر تنها مسیر دریافت SDK تست Robolectric را عوض می‌کند، نه تنظیمات API پرتال یا خروجی APK.

### ۲. `.github/workflows/build.yml`

مرحلهٔ `Cache Robolectric test SDKs` به GitHub Actions افزوده شد. بعد از دانلود موفق اولیه، فایل‌های آزمایشی Android 15 در کش مخزن GitHub ذخیره می‌شوند تا اجرای بعدی در صورت وجود کش نیاز به دانلود دوباره نداشته باشد. از `actions/cache@v5` استفاده شده است.

تست‌ها **حذف یا Skip نشده‌اند** و در صورت شکست واقعی همچنان Release ساخته نخواهد شد. مراحل گزارش خطا و آپلود گزارش قبلی حفظ شده‌اند.

## چه چیزهایی تغییر نکرد؟

- کد Kotlin و XML اپ
- کد یا دیتابیس پرتال
- کلید امضا و چهار Secret گیت‌هاب
- SHA-256 گواهی امضا
- `applicationId`, `versionCode`, `versionName`
- الزام یا اختیاری بودن مجوزهای گوشی، نحوه دریافت اعلان و منطق ثبت تردد

## اعمال اصلاحیه

۱. دو فایل `app/build.gradle.kts` و `.github/workflows/build.yml` را در مخزن `faipco-portal-android` جایگزین و Commit کنید. (یا همهٔ سورس جدید را جایگزین کنید.)

۲. از **Actions → Build Production APK → Run workflow** دوباره ساخت را اجرا کنید. نیازی به اجرای `Create signing key` نیست.

۳. اگر دوباره شکست خورد، Artifact گزارش `android-failed-tests-...` را بفرستید. این بار خطای جدید مشخص می‌کند آیا مشکل شبکه باقی است یا پس از دریافت SDK، تست واقعی هم خطا دارد.

> این اصلاحیه با شواهد گزارش و مستندات Robolectric طراحی و از نظر ساختار فایل بررسی شده است. اجرای موفق Gradle روی GitHub باید با یک Run جدید تأیید شود؛ در این محیط کامپایل/تست کامل اندروید انجام نشده است.

منابع فنی: https://robolectric.org/configuring/ و https://android.googlesource.com/platform/external/robolectric/+/refs/heads/upstream-google/settings.gradle.kts

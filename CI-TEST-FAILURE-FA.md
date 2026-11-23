# تشخیص شکست تست در GitHub Actions — FAIPCO Android

## خطای مشاهده‌شده

```
Execution failed for task ':app:testDebugUnitTest'.
There were failing tests.
```

این خطا به معنی شکست حداقل یک تست واحد است. از متن بالا نمی‌توان نام تست یا علت آن را تشخیص داد؛ این خطا با شکست کامپایل APK، امضا یا Keystore یکسان نیست.

## تغییر انجام‌شده در Workflow

فقط `.github/workflows/build.yml` برای عیب‌یابی تغییر کرده است:

1. `:app:testDebugUnitTest` جدا از `:app:assembleRelease` اجرا می‌شود. تست‌ها حذف یا بی‌اثر نشده‌اند.
2. در صورت شکست تست، XMLهای JUnit خوانده شده و نام، پیام و بخشی از Stack Trace تست شکست‌خورده داخل لاگ Actions چاپ می‌شود.
3. همان موقع گزارش HTML و XML در Artifact با نام `android-failed-tests-<run_number>` ذخیره می‌شود (۷ روز).
4. مرحله ساخت Release فقط در صورت موفقیت تست اجرا می‌شود.

کلید امضا، SHA-256، `applicationId`، سیاست دسترسی‌ها، کد اندروید و کد پرتال تغییر نکرده‌اند.

## دستور کار

1. فقط فایل Workflow موجود در این بسته را جایگزین `.github/workflows/build.yml` در مخزن کن، Commit کن.
2. GitHub > Actions > Build Production APK > Run workflow را اجرا کن؛ نیازی به تولید مجدد کلید نیست.
3. اگر تست دوباره شکست خورد، مرحله `Show failed tests in Actions log` را باز کن و خروجی `FAILED: ...` به همراه متن خطا را ارسال کن.
4. یا از انتهای صفحه همان اجرای GitHub، Artifact با نام `android-failed-tests-...` را دانلود کن و فایل‌های زیر را بررسی کن:
   - `test-results/testDebugUnitTest/TEST-*.xml` (نام دقیق کلاس‌ها و خطاها)
   - `reports/tests/testDebugUnitTest/index.html` (گزارش قابل مشاهده در مرورگر)
5. تنها گزارش شکست را بفرست. فایل JKS، Base64 یا Secrets را نفرست.

**توجه:** فایل `file:///home/runner/work/.../index.html` روی Runner موقت GitHub قرار دارد؛ از کامپیوتر خودت مستقیم باز نمی‌شود. Artifact جدید راه دانلود آن است.

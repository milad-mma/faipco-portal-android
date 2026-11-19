package ir.faipco.portal

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * کارهای پس‌زمینه‌ی کوتاه (WorkManager): ارسال رویدادها، همگام‌سازی محدوده‌ها، گزارش وضعیت و «آنلاین در محیط کار».
 */
object Work {
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * ارسال صف ورود/خروج. فاصله‌ی تلاش دوباره خطی (۳۰، ۶۰، ۹۰ ثانیه، ...) است، نه نمایی: روی Wi-Fi بدون اینترنت (محیط
     * کار) تلاش‌ها شکست می‌خورند و با فاصله‌ی نمایی بعد از چند ساعت به انتظارهای چندساعته می‌رسید. fresh: کار در انتظار
     * جایگزین می‌شود (اینترنت تازه وصل شده؛ ارسال دوباره بی‌اثر است چون سرور شناسه‌ی هر رویداد را می‌شناسد).
     */
    fun uploadNow(ctx: Context, fresh: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .build()
        val policy = if (fresh) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        WorkManager.getInstance(ctx).enqueueUniqueWork("upload", policy, request)
    }

    fun uploadDiagNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<DiagUploadWorker>()
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("diag-upload", ExistingWorkPolicy.KEEP, request)
    }

    fun uploadOnlineNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<OnlineUploadWorker>()
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("online-upload", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** وضعیت کلید قابلیت اپ اندروید در پرتال را (وقتی اینترنت هست) می‌پرسد و ذخیره می‌کند. */
    fun checkFeatureNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<FeatureWorker>().setConstraints(network).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("feature-check", ExistingWorkPolicy.REPLACE, request)
    }

    fun syncNow(ctx: Context, forceRegister: Boolean) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf("force" to forceRegister))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("sync", ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * اتصال خودکار: چند بار در windowMinutes دقیقه‌ی بعد از باز شدن اپ از سرور می‌پرسد که آیا کد این گوشی در پرتال
     * به حسابی وصل شده است (فاصله‌ها ۱۰، ۲۰، ۳۰، ... ثانیه).
     */
    fun startLinking(ctx: Context, windowMinutes: Int) {
        val request = OneTimeWorkRequestBuilder<LinkWorker>()
            .setInputData(workDataOf("window" to windowMinutes))
            .setInitialDelay(5, TimeUnit.SECONDS)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("link", ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * روزی یک‌بار: گزارش وضعیت به سرور و گرفتن تغییرات محدوده‌ها (مصرف ناچیز).
     * هر ۱۵ دقیقه (کمترین فاصله‌ی مجاز، فقط وقتی گوشی آنلاین است): WatchWorker — وضعیت دسترسی‌ها اگر عوض شده باشد
     * (کاربر دسترسی موقعیت/اعلان را گرفته یا GPS را خاموش کرده ← پرتالِ داخل اپ قفل می‌شود) و «هنوز آنلاین» داخل محدوده.
     */
    fun schedulePeriodic(ctx: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(24, TimeUnit.HOURS)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("daily-sync", ExistingPeriodicWorkPolicy.KEEP, request)
        val watch = PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("watch", ExistingPeriodicWorkPolicy.KEEP, watch)
    }

    /** قابلیت در پرتال خاموش شد: وضعیت ذخیره و محدوده‌ها/مراقبت شبکه برداشته می‌شوند. */
    suspend fun featureTurnedOff(ctx: Context) {
        Prefs.setFeatureEnabled(ctx, false)
        GeofenceController.clear(ctx)
    }

    /** یک‌بار، به‌محض آنلاین بودن: وضعیت اگر عوض شده (WatchWorker بدون انتظار ۱۵ دقیقه). */
    fun reportStatusSoon(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<WatchWorker>()
            .setInputData(workDataOf("alive" to false))
            .setConstraints(network)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("watch-now", ExistingWorkPolicy.KEEP, request)
    }

    /** وضعیت فعلی را فقط اگر با آخرین گزارش فرق دارد (یا force) به سرور می‌فرستد. */
    fun reportStatusIfChanged(ctx: Context, token: String, force: Boolean = false) {
        val status = DeviceState.statusJson(ctx)
        val text = status.toString()
        if (!force && text == Prefs.lastStatusSent(ctx)) return
        Api.status(token, status)
        Prefs.setLastStatusSent(ctx, text)
    }

    /**
     * توکن باطل شد (مدیر گوشی را باطل کرد): پاک‌کردن توکن و محدوده‌ها — فقط اگر هنوز همان توکنی است که رد شد؛
     * اگر در این فاصله اتصال خودکار توکن تازه گرفته باشد، 401 مربوط به توکن قدیمی است و چیزی پاک نمی‌شود.
     */
    suspend fun handleRevoked(ctx: Context, rejectedToken: String) {
        if (Prefs.deviceToken(ctx) != rejectedToken) return
        Prefs.setDeviceToken(ctx, null)
        GeofenceController.clear(ctx)
    }
}

class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val token = Prefs.deviceToken(applicationContext) ?: return@withContext Result.success()
        val all = Prefs.queue(applicationContext)
        if (all.length() == 0) return@withContext Result.success()
        // سرور حداکثر ۱۰۰ رویداد در هر درخواست می‌پذیرد (صف تا ۲۰۰ نگه می‌دارد)؛ بقیه در اجرای بعدی
        val queue = JSONArray().apply { for (i in 0 until minOf(100, all.length())) put(all.getJSONObject(i)) }
        try {
            val results = Api.events(applicationContext, token, queue).optJSONArray("results")
            val done = mutableSetOf<String>()
            val messages = mutableListOf<String>()
            if (results != null) {
                for (i in 0 until results.length()) {
                    val r = results.getJSONObject(i)
                    done += r.optString("id")
                    r.optString("message").takeIf { it.isNotBlank() && it != "null" }?.let { messages += it }
                }
            }
            Prefs.removeEvents(applicationContext, done)
            messages.forEach { Notifier.show(applicationContext, it) }
            if (done.isNotEmpty() && Prefs.queue(applicationContext).length() > 0) Work.uploadNow(applicationContext)
            Result.success()
        } catch (e: ApiException) {
            when (e.code) {
                401 -> { Work.handleRevoked(applicationContext, token); Result.success() }
                404 -> { Work.featureTurnedOff(applicationContext); Result.success() } // صف می‌ماند برای روشن شدن دوباره
                in 500..599 -> Result.retry()
                // سرور کل دسته را نپذیرفت (مثلاً یک رویداد خراب): قبلاً صف برای همیشه گیر می‌کرد و هیچ ورود/خروج بعدی
                // ارسال نمی‌شد. حالا یکی‌یکی فرستاده می‌شوند و فقط رویدادی که خودش رد می‌شود کنار گذاشته می‌شود
                else -> uploadOneByOne(token, queue)
            }
        } catch (e: IOException) {
            Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.report(applicationContext, "UploadWorker", e)
            Result.retry()
        }
    }

    private fun uploadOneByOne(token: String, queue: JSONArray): Result {
        val ctx = applicationContext
        for (i in 0 until queue.length()) {
            val event = queue.getJSONObject(i)
            val id = event.optString("id")
            try {
                val res = Api.events(ctx, token, JSONArray().put(event)).optJSONArray("results")
                val r = res?.optJSONObject(0)
                r?.optString("message")?.takeIf { it.isNotBlank() && it != "null" }?.let { Notifier.show(ctx, it) }
                Prefs.removeEvents(ctx, setOf(id))
            } catch (e: ApiException) {
                // فقط وقتی خودِ سرور پرتال رویداد را نامعتبر دانست (400/422) کنار گذاشته می‌شود؛ هر پاسخ دیگر (پروکسی، فایروال،
                // محدودیت تعداد، 5xx) یعنی بعداً دوباره — ورود/خروج نباید با یک خطای گذرا برای همیشه پاک شود
                if (e.code != 400 && e.code != 422) return Result.retry()
                Diag.report(ctx, "UploadWorker.drop", e, "رویداد ${event.optString("transition")} رد شد: ${e.message}")
                Prefs.removeEvents(ctx, setOf(id))
            } catch (e: IOException) {
                return Result.retry()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.report(ctx, "UploadWorker", e) // مثلاً پاسخ HTML یک Captive Portal به‌جای JSON
                return Result.retry()
            }
        }
        if (Prefs.queue(ctx).length() > 0) Work.uploadNow(ctx)
        return Result.success()
    }
}

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val token = Prefs.deviceToken(ctx) ?: return@withContext Result.success()
        // force فقط در اجرای اول: تکرارِ بعد از خطای شبکه (گوشی بی‌اینترنت) نباید هر بار محدوده‌ها را پاک و دوباره ثبت کند
        // (هر ثبت دوباره یک «ورود» تازه با INITIAL_TRIGGER می‌سازد و خروج در فاصله‌ی برداشته بودن محدوده‌ها گم می‌شود)
        val force = inputData.getBoolean("force", false) && runAttemptCount == 0
        // اول با پیکربندی ذخیره‌شده (بدون نیاز به اینترنت؛ مهم بعد از ری‌استارت گوشی)
        Prefs.geofenceConfig(ctx)?.let { GeofenceController.apply(ctx, it, force) }
        try {
            // وضعیت اول (مستقل از گرفتن محدوده‌ها؛ مثلاً بعد از روشن کردن دوباره‌ی GPS از صفحه‌ی دسترسی‌ها، قفل پرتال باید
            // بدون معطلی باز شود)، و بعد از ثبت محدوده‌ها دوباره اگر عوض شده
            Work.reportStatusIfChanged(ctx, token, force = true)
            Prefs.setFeatureEnabled(ctx, true)
            val config = Api.geofences(token)
            Prefs.setGeofenceConfig(ctx, config)
            GeofenceController.apply(ctx, config, force = false)
            Work.reportStatusIfChanged(ctx, token)
            if (Prefs.queue(ctx).length() > 0) Work.uploadNow(ctx)
            if (Prefs.onlineQueue(ctx).length() > 0) Work.uploadOnlineNow(ctx)
            Result.success()
        } catch (e: ApiException) {
            when (e.code) {
                401 -> { Work.handleRevoked(ctx, token); Result.success() }
                404 -> { Work.featureTurnedOff(ctx); Result.success() } // قابلیت در پرتال خاموش شد
                else -> Result.retry()
            }
        } catch (e: IOException) {
            Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.report(ctx, "SyncWorker", e)
            Result.retry()
        }
    }
}

/** وضعیت کلید قابلیت اپ اندروید؛ خاموش ← محدوده‌ها و مراقبت‌ها برداشته می‌شوند، روشن شدن دوباره ← همگام‌سازی. */
class FeatureWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        when (Api.featureEnabled()) {
            false -> Work.featureTurnedOff(ctx)
            true -> {
                val wasOff = !Prefs.featureEnabled(ctx)
                Prefs.setFeatureEnabled(ctx, true)
                if (wasOff && Prefs.deviceToken(ctx) != null) Work.syncNow(ctx, forceRegister = true)
            }
            null -> Unit
        }
        Result.success()
    }
}

/** اتصال خودکار: کد ساخته‌شده توسط اپ (Prefs.newLinkNonce) را به توکن دستگاه تبدیل می‌کند، وقتی پرتال آن را وصل کرده باشد. */
class LinkWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val (nonce, created) = Prefs.linkNonce(ctx) ?: return@withContext Result.success()
        val windowMs = inputData.getInt("window", 15) * 60_000L
        if (System.currentTimeMillis() - created > windowMs) return@withContext Result.success()
        try {
            val res = Api.register(nonce, DeviceState.registerInfo(ctx))
            Prefs.setDeviceToken(ctx, res.getString("device_token"))
            Prefs.clearLinkNonce(ctx)
            Work.syncNow(ctx, forceRegister = true)
            Result.success()
        } catch (e: ApiException) {
            when (e.code) {
                400 -> Result.retry() // هنوز کسی با این کد وارد پرتال نشده
                404, 410 -> Result.success() // قابلیت اپ خاموش است / کد مصرف‌شده یا منقضی
                in 500..599 -> Result.retry()
                else -> Result.success()
            }
        } catch (e: IOException) {
            Result.retry()
        }
    }
}

/** ارسال گزارش‌های «آنلاین در محیط کار»؛ سرور ارسال دوباره را نادیده می‌گیرد، پس همه‌ی ارسال‌شده‌ها از صف پاک می‌شوند. */
class OnlineUploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val token = Prefs.deviceToken(ctx) ?: return@withContext Result.success()
        val queue = Prefs.onlineQueue(ctx)
        if (queue.length() == 0) return@withContext Result.success()
        val ids = (0 until queue.length()).map { queue.getJSONObject(it).optString("id") }.toSet()
        try {
            Api.connectivity(ctx, token, queue)
            Prefs.removeOnline(ctx, ids)
            Result.success()
        } catch (e: ApiException) {
            when (e.code) {
                401 -> { Work.handleRevoked(ctx, token); Result.success() }
                404, 422 -> { Prefs.removeOnline(ctx, ids); Result.success() } // سرور قدیمی / قابلیت خاموش / داده‌ی نامعتبر
                in 500..599 -> Result.retry()
                else -> Result.failure()
            }
        } catch (e: IOException) {
            Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.report(ctx, "OnlineUploadWorker", e)
            Result.retry()
        }
    }
}

/**
 * هر ۱۵ دقیقه وقتی گوشی آنلاین است: (۱) وضعیت دسترسی‌ها اگر عوض شده به سرور (پشتیبان قفل دسترسی‌ها در پرتال)،
 * (۲) اگر داخل محدوده‌ی سایت است، «هنوز آنلاین» (alive) برای «آنلاین در محیط کار».
 */
class WatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val token = Prefs.deviceToken(ctx) ?: return@withContext Result.success()
        if (inputData.getBoolean("alive", true)) Online.record(ctx, "alive")
        // ورود/خروجِ مانده در صف (مثلاً بعد از ساعت‌ها بی‌اینترنتی): حداکثر هر ۱۵ دقیقه یک تلاش تازه، بدون انتظار تلاش قبلی
        if (Prefs.queue(ctx).length() > 0) Work.uploadNow(ctx, fresh = true)
        if (Prefs.diagQueue(ctx).length() > 0) Work.uploadDiagNow(ctx)
        try {
            Work.reportStatusIfChanged(ctx, token)
        } catch (e: ApiException) {
            if (e.code == 401) Work.handleRevoked(ctx, token)
            if (e.code == 404) Work.featureTurnedOff(ctx)
        } catch (e: IOException) {
            // دفعه‌ی بعد
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.report(ctx, "WatchWorker", e)
        }
        Result.success()
    }
}

/** ارسال خطاهای بخش بومی اپ («گزارش خطاها»)؛ 404 = قابلیت اپ خاموش ← صف پاک می‌شود. */
class DiagUploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val token = Prefs.deviceToken(ctx) ?: return@withContext Result.success()
        val queue = Prefs.diagQueue(ctx)
        if (queue.length() == 0) return@withContext Result.success()
        val ids = (0 until queue.length()).map { queue.getJSONObject(it).optString("id") }.toSet()
        try {
            Api.errors(token, queue)
            Prefs.removeDiag(ctx, ids)
            Result.success()
        } catch (e: ApiException) {
            when (e.code) {
                401 -> { Work.handleRevoked(ctx, token); Result.success() }
                in 500..599 -> Result.retry()
                else -> { Prefs.removeDiag(ctx, ids); Result.success() } // قابلیت خاموش / داده‌ی نامعتبر
            }
        } catch (e: IOException) {
            Result.retry()
        }
    }
}

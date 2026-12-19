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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * کارهای پس‌زمینه‌ی کوتاه (WorkManager): ارسال رویدادها، همگام‌سازی محدوده‌ها، گزارش وضعیت و «آنلاین در محیط کار».
 */
object Work {
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private val featureSettingsMutex = Mutex()
    private val featureRefreshCache = FeatureRefreshCache()

    /** A disabled native feature must not even initialize protected credentials. */
    internal fun activeSession(ctx: Context): DeviceSession? =
        if (Prefs.featureEnabled(ctx)) Prefs.session(ctx) else null

    /**
     * ارسال صف ورود/خروج. فاصله‌ی تلاش دوباره خطی (۳۰، ۶۰، ۹۰ ثانیه، ...) است، نه نمایی: روی Wi-Fi بدون اینترنت (محیط
     * کار) تلاش‌ها شکست می‌خورند و با فاصله‌ی نمایی بعد از چند ساعت به انتظارهای چندساعته می‌رسید. fresh: کار در انتظار
     * جایگزین می‌شود (اینترنت تازه وصل شده؛ ارسال دوباره بی‌اثر است چون سرور شناسه‌ی هر رویداد را می‌شناسد).
     */
    fun uploadNow(ctx: Context, fresh: Boolean = false) {
        if (!Prefs.featureEnabled(ctx)) return
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .build()
        val policy = if (fresh) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        WorkManager.getInstance(ctx).enqueueUniqueWork("upload", policy, request)
    }

    fun uploadDiagNow(ctx: Context) {
        if (!Prefs.featureEnabled(ctx)) return
        val request = OneTimeWorkRequestBuilder<DiagUploadWorker>()
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("diag-upload", ExistingWorkPolicy.KEEP, request)
    }

    fun uploadOnlineNow(ctx: Context) {
        if (!Prefs.featureEnabled(ctx)) return
        val request = OneTimeWorkRequestBuilder<OnlineUploadWorker>()
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("online-upload", ExistingWorkPolicy.KEEP, request)
    }

    /** وضعیت کلید قابلیت اپ اندروید در پرتال را (وقتی اینترنت هست) می‌پرسد و ذخیره می‌کند. */
    fun checkFeatureNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<FeatureWorker>().build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("feature-check", ExistingWorkPolicy.KEEP, request)
    }

    fun syncNow(ctx: Context, forceRegister: Boolean) {
        if (!Prefs.featureEnabled(ctx)) return
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf("force" to forceRegister))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("sync", ExistingWorkPolicy.REPLACE, request)
    }

    /** Schedule the exact launch attempt. The secret nonce stays in encrypted preferences. */
    fun startLinking(ctx: Context, attemptId: String) = enqueueLink(ctx, attemptId, ExistingWorkPolicy.REPLACE)

    /** Resume an unfinished launch after process death, without rotating its nonce or replacing live work. */
    fun resumeLinking(ctx: Context) {
        if (!Prefs.featureEnabled(ctx)) return
        val pending = Prefs.pendingLink(ctx) ?: return
        if (AutoLinkPolicy.expired(pending.createdElapsedMs, pending.bootCount, Clock.elapsed(), Clock.bootCount(ctx))) {
            Prefs.discardLink(ctx, pending.id)
            return
        }
        enqueueLink(ctx, pending.id, ExistingWorkPolicy.KEEP)
    }

    private fun enqueueLink(ctx: Context, attemptId: String, policy: ExistingWorkPolicy) {
        if (!Prefs.featureEnabled(ctx)) return
        val request = OneTimeWorkRequestBuilder<LinkWorker>()
            .setInputData(workDataOf(AutoLinkPolicy.WORK_INPUT_ID to attemptId))
            .setInitialDelay(1, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("link", policy, request)
    }

    /**
     * روزی یک‌بار: گزارش وضعیت به سرور و گرفتن تغییرات محدوده‌ها (مصرف ناچیز).
     * هر ۱۵ دقیقه (کمترین فاصله‌ی مجاز، با تلاش مستقیم برای اتصال به پرتال): WatchWorker — وضعیت دسترسی‌ها اگر عوض شده باشد
     * (کاربر دسترسی موقعیت/اعلان را گرفته یا GPS را خاموش کرده ← پرتالِ داخل اپ قفل می‌شود) و «هنوز آنلاین» داخل محدوده.
     */
    fun schedulePeriodic(ctx: Context) {
        // The corporate network may reach the portal without Android validating Internet access.
        // UPDATE also removes legacy constraints from installations upgraded in place.
        val feature = PeriodicWorkRequestBuilder<FeatureWorker>(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("feature-refresh", ExistingPeriodicWorkPolicy.UPDATE, feature)
        val request = PeriodicWorkRequestBuilder<SyncWorker>(24, TimeUnit.HOURS)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("daily-sync", ExistingPeriodicWorkPolicy.KEEP, request)
        val watch = PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("watch", ExistingPeriodicWorkPolicy.UPDATE, watch)
    }

    /** Both background checks and the setup screen use the same fetch/cache/master-toggle path. */
    suspend fun refreshFeatureSettings(ctx: Context): FeatureSettings? = withContext(Dispatchers.IO) {
        featureSettingsMutex.withLock {
            featureRefreshCache.current(Clock.elapsed())?.let { return@withLock it }
            val settings = Api.featureSettings()
            applyFeatureSettingsLocked(ctx, settings)
            // Only a successful response is coalesced. Errors still preserve persisted
            // policy and can be retried immediately by another caller.
            if (settings != null) featureRefreshCache.record(Clock.elapsed(), settings)
            settings
        }
    }

    suspend fun applyFeatureSettings(ctx: Context, settings: FeatureSettings?) = withContext(Dispatchers.IO) {
        featureSettingsMutex.withLock {
            // A 404 from another endpoint must invalidate a recent cached ON response.
            featureRefreshCache.invalidate()
            applyFeatureSettingsLocked(ctx, settings)
        }
    }

    private suspend fun applyFeatureSettingsLocked(ctx: Context, settings: FeatureSettings?) {
        if (settings == null) return // Failed fetches never loosen or tighten saved requirements.
        val wasEnabled = Prefs.applyFeatureSettings(ctx, settings)
        InboxNetworkReceiver.update(ctx)
        if (!settings.enabled) {
            WidgetSummary.clear(ctx)
            GeofenceController.clear(ctx)
        } else if (!wasEnabled && Prefs.deviceToken(ctx) != null) {
            syncNow(ctx, forceRegister = true)
        }
        // Changing permission requirements alone does not alter geofence configuration,
        // generations, queues, or genuine operating-system permission state.
    }

    /** قابلیت در پرتال خاموش شد: وضعیت ذخیره و محدوده‌ها/مراقبت شبکه برداشته می‌شوند. */
    suspend fun featureTurnedOff(ctx: Context) = applyFeatureSettings(ctx, FeatureSettings(enabled = false))

    /** یک‌بار، با اتصال مستقیم به پرتال: وضعیت اگر عوض شده (WatchWorker بدون انتظار ۱۵ دقیقه). */
    fun reportStatusSoon(ctx: Context) {
        if (!Prefs.featureEnabled(ctx)) return
        val request = OneTimeWorkRequestBuilder<WatchWorker>()
            .setInputData(workDataOf("alive" to false))
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("watch-now", ExistingWorkPolicy.KEEP, request)
    }

    /** وضعیت فعلی را فقط اگر با آخرین گزارش فرق دارد (یا force) به سرور می‌فرستد. */
    fun reportStatusIfChanged(ctx: Context, token: String, force: Boolean = false) {
        if (!Prefs.featureEnabled(ctx)) return
        val status = DeviceState.statusJson(ctx)
        val text = status.toString()
        if (!force && text == Prefs.lastStatusSent(ctx)) return
        val reply = Api.status(token, status)
        InboxNetworkReceiver.update(ctx)
        if (status.optBoolean("notifications") && Prefs.deviceToken(ctx) == token) NativeInbox.linked()
        reply.optJSONArray("previous_event_owners")?.let {
            if (Prefs.reclaimEvents(ctx, token, it)) uploadNow(ctx)
        }
        if (Prefs.deviceToken(ctx) == token) Prefs.setLastStatusSent(ctx, text)
    }

    /**
     * توکن باطل شد (مدیر گوشی را باطل کرد): پاک‌کردن توکن و محدوده‌ها — فقط اگر هنوز همان توکنی است که رد شد؛
     * اگر در این فاصله اتصال خودکار توکن تازه گرفته باشد، 401 مربوط به توکن قدیمی است و چیزی پاک نمی‌شود.
     */
    suspend fun handleRevoked(ctx: Context, rejectedToken: String) {
        DeviceRegistration.revoked(ctx, rejectedToken)
        InboxNetworkReceiver.update(ctx)
    }
}

class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val session = Work.activeSession(applicationContext) ?: return@withContext Result.success()
        val token = session.token
        val all = Prefs.queue(applicationContext, session)
        if (all.length() == 0) return@withContext Result.success()
        // فقط رویدادهای همین مالک، حداکثر ۱۰۰ مورد در هر درخواست؛ بقیه برای نوبت بعد می‌مانند.
        val queue = JSONArray().apply { for (i in 0 until minOf(100, all.length())) put(all.getJSONObject(i)) }
        try {
            val results = Api.events(applicationContext, token, queue).optJSONArray("results")
            val done = mutableSetOf<String>()
            if (results != null) {
                for (i in 0 until results.length()) {
                    val r = results.getJSONObject(i)
                    done += r.optString("id")
                }
            }
            // ثبت خودکار تردد بی‌اعلان است؛ فقط تأییدهای سرور برای پیش‌برد صف استفاده می‌شوند.
            val sent = (0 until queue.length()).map { queue.getJSONObject(it).getString("id") }.toSet()
            if (done.isEmpty() || !sent.containsAll(done)) return@withContext Result.retry()
            Prefs.removeEvents(applicationContext, done, session)
            if (done.isNotEmpty() && Prefs.queue(applicationContext, session).length() > 0) Work.uploadNow(applicationContext)
            Result.success()
        } catch (e: ApiException) {
            when (e.code) {
                401 -> { Work.handleRevoked(applicationContext, token); Result.success() }
                404 -> { Work.featureTurnedOff(applicationContext); Result.success() } // صف می‌ماند برای روشن شدن دوباره
                in 500..599 -> Result.retry()
                // سرور کل دسته را نپذیرفت (مثلاً یک رویداد خراب): قبلاً صف برای همیشه گیر می‌کرد و هیچ ورود/خروج بعدی
                // ارسال نمی‌شد. حالا یکی‌یکی فرستاده می‌شوند و فقط رویدادی که خودش رد می‌شود کنار گذاشته می‌شود
                else -> uploadOneByOne(session, queue)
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

    private fun uploadOneByOne(session: DeviceSession, queue: JSONArray): Result {
        val ctx = applicationContext
        val token = session.token
        for (i in 0 until queue.length()) {
            if (!Prefs.featureEnabled(ctx)) return Result.success()
            val event = queue.getJSONObject(i)
            val id = event.optString("id")
            try {
                val ack = Api.events(ctx, token, JSONArray().put(event)).optJSONArray("results")
                if (ack?.optJSONObject(0)?.optString("id") != id) return Result.retry()
                Prefs.removeEvents(ctx, setOf(id), session)
            } catch (e: ApiException) {
                // فقط وقتی خودِ سرور پرتال رویداد را نامعتبر دانست (400/422) کنار گذاشته می‌شود؛ هر پاسخ دیگر (پروکسی، فایروال،
                // محدودیت تعداد، 5xx) یعنی بعداً دوباره — ورود/خروج نباید با یک خطای گذرا برای همیشه پاک شود
                if (e.code != 400 && e.code != 422) return Result.retry()
                Diag.report(ctx, "UploadWorker.drop", e, "رویداد ${event.optString("transition")} رد شد: ${e.message}")
                Prefs.removeEvents(ctx, setOf(id), session)
            } catch (e: IOException) {
                return Result.retry()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.report(ctx, "UploadWorker", e) // مثلاً پاسخ HTML یک Captive Portal به‌جای JSON
                return Result.retry()
            }
        }
        if (Prefs.queue(ctx, session).length() > 0) Work.uploadNow(ctx)
        return Result.success()
    }
}

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val session = Work.activeSession(ctx) ?: return@withContext Result.success()
        val token = session.token
        // force فقط در اجرای اول: تکرارِ بعد از خطای شبکه (گوشی بی‌اینترنت) نباید هر بار محدوده‌ها را پاک و دوباره ثبت کند
        // (هر ثبت دوباره یک «ورود» تازه با INITIAL_TRIGGER می‌سازد و خروج در فاصله‌ی برداشته بودن محدوده‌ها گم می‌شود)
        val force = inputData.getBoolean("force", false) && runAttemptCount == 0
        try {
            // Publish grants even if restoring a cached geofence fails or takes time.
            Work.reportStatusIfChanged(ctx, token, force = true)
            // Cached configuration belongs to this server device ID. Serialize OS application
            // with registration so a suspended old sync cannot restore another owner's fences.
            if (!DeviceRegistration.withCurrentSession(ctx, session) {
                val cached = Prefs.geofenceConfig(ctx)
                if (cached != null) GeofenceController.apply(ctx, cached, force, session)
                else GeofenceController.clear(ctx, session)
            }) return@withContext Result.success()
            if (!Prefs.featureEnabled(ctx)) return@withContext Result.success()
            val config = Api.geofences(token)
            // An older successful response must not undo a newer master-off snapshot.
            // Only the public feature refresh can re-enable native integration.
            if (!Prefs.featureEnabled(ctx)) return@withContext Result.success()
            if (!DeviceRegistration.withCurrentSession(ctx, session) {
                if (Prefs.setGeofenceConfig(ctx, config, session)) {
                    Online.update(ctx)
                    GeofenceController.apply(ctx, config, force = false, owner = session)
                }
            }) return@withContext Result.success()
            Work.reportStatusIfChanged(ctx, token)
            if (Prefs.queue(ctx, session).length() > 0) Work.uploadNow(ctx)
            if (Prefs.onlineQueue(ctx, session).length() > 0) Work.uploadOnlineNow(ctx)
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
        Work.refreshFeatureSettings(applicationContext)
        Result.success()
    }
}

/** Wait for the existing web login to claim this launch's nonce, then persist its device identity. */
class LinkWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val attemptId = inputData.getString(AutoLinkPolicy.WORK_INPUT_ID) ?: return@withContext Result.success()
        val sliceStarted = Clock.elapsed()
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!Prefs.featureEnabled(ctx)) return@withContext Result.success()
            val pending = Prefs.pendingLink(ctx)?.takeIf { it.id == attemptId }
                ?: return@withContext Result.success()
            if (AutoLinkPolicy.expired(pending.createdElapsedMs, pending.bootCount, Clock.elapsed(), Clock.bootCount(ctx))) {
                Prefs.discardLink(ctx, attemptId)
                return@withContext Result.success()
            }
            try {
                DeviceRegistration.automatic(ctx, attemptId)
                return@withContext Result.success()
            } catch (e: ApiException) {
                when {
                    e.code == 400 -> Unit // Waiting for the authenticated browser claim, not a failed login.
                    AutoLinkPolicy.transientHttp(e.code) -> return@withContext Result.retry()
                    else -> {
                        Prefs.discardLink(ctx, attemptId)
                        if (e.code == 404) Work.featureTurnedOff(ctx)
                        // A consumed code cannot recover a lost server response. A fresh real app
                        // launch supplies a new code; an older working session is never erased here.
                        if (e.code != 404) Diag.report(ctx, "LinkWorker.registration", e)
                        return@withContext Result.success()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                return@withContext Result.retry()
            } catch (e: Exception) {
                Diag.report(ctx, "LinkWorker", e)
                return@withContext Result.retry()
            }
            val remaining = AutoLinkPolicy.WORK_SLICE_MS - (Clock.elapsed() - sliceStarted)
            if (remaining <= 0) return@withContext Result.retry()
            delay(minOf(remaining, AutoLinkPolicy.pollDelayMs(Clock.elapsed() - pending.createdElapsedMs)))
        }
        @Suppress("UNREACHABLE_CODE")
        Result.success()
    }
}

/** ارسال گزارش‌های «آنلاین در محیط کار»؛ سرور ارسال دوباره را نادیده می‌گیرد، پس همه‌ی ارسال‌شده‌ها از صف پاک می‌شوند. */
class OnlineUploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    companion object {
        // Reuse the monotonic epoch so adjacent batches do not acquire artificial gaps.
        private var epoch: Long? = null
    }
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val session = Work.activeSession(ctx) ?: return@withContext Result.success()
        val token = session.token
        val all = Prefs.onlineQueue(ctx, session)
        val queue = JSONArray().apply { for (i in 0 until minOf(200, all.length())) put(all.getJSONObject(i)) }
        if (queue.length() == 0) return@withContext Result.success()
        val ids = (0 until queue.length()).map { queue.getJSONObject(it).optString("id") }.toSet()
        try {
            val before = Clock.elapsed()
            val response = Api.workWindows(token)
            val anchor = before + (Clock.elapsed() - before) / 2
            val windows = response.getJSONArray("windows")
            val estimate = response.getLong("server_ms") - anchor
            val offset = epoch?.takeIf { kotlin.math.abs(it - estimate) < 2000L } ?: estimate
            epoch = offset
            val server = offset + anchor
            val boot = Clock.bootCount(ctx)
            Online.presenceConfirmed((0 until windows.length()).any {
                windows.getJSONArray(it).getLong(1) >= server - 5000L
            })
            val intervals = JSONArray()
            val done = mutableSetOf<String>()
            for (i in 0 until queue.length()) {
                val event = queue.getJSONObject(i)
                val id = event.getString("id")
                val age = anchor - event.optLong("elapsed_ms", -1L)
                val length = event.optLong("length_ms", 0L)
                if (length !in 1000L..90_000L || age !in 0L..86_400_000L ||
                    (boot != null && event.optInt("boot_count", -1) != boot)) {
                    done.add(id)
                    continue
                }
                // Retry very recent samples locally when time-clock data has not arrived yet.
                val previousSize = intervals.length()
                val end = server - age
                for (j in 0 until windows.length()) {
                    val window = windows.getJSONArray(j)
                    val startMs = maxOf(end - length, window.getLong(0))
                    val endMs = minOf(end, window.getLong(1))
                    if (endMs - startMs >= 1000L) intervals.put(JSONObject()
                        .put("start_ms", startMs).put("end_ms", endMs)
                        .put("ended", event.optBoolean("ended") || endMs < end - 2000L))
                }
                if (intervals.length() != previousSize || age >= 90_000L || !response.optBoolean("enabled"))
                    done.add(id)
            }
            if (Prefs.session(ctx) != session) return@withContext Result.success()
            if (intervals.length() > 0) Api.connectivity(ctx, token, intervals)
            Prefs.removeOnline(ctx, done)
            if (all.length() > queue.length() && done.isNotEmpty()) return@withContext Result.retry()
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
 * تقریباً هر ۱۵ دقیقه در صورت اجازهٔ سیستم: (۱) وضعیت دسترسی‌ها اگر عوض شده به سرور (پشتیبان قفل دسترسی‌ها در پرتال)،
 * (۲) اگر داخل محدوده‌ی سایت است، «هنوز آنلاین» (alive) برای «آنلاین در محیط کار».
 */
class WatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val session = Work.activeSession(ctx) ?: return@withContext Result.success()
        NotificationClicks.retry(ctx)
        runCatching { NativeInbox.receive(ctx, session, wait = false) }
        val token = session.token
        Online.update(ctx)
        if (Prefs.onlineQueue(ctx, session).length() > 0) Work.uploadOnlineNow(ctx)
        // ورود/خروجِ مانده در صف (مثلاً بعد از ساعت‌ها بی‌اینترنتی): حداکثر هر ۱۵ دقیقه یک تلاش تازه، بدون انتظار تلاش قبلی
        if (Prefs.queue(ctx, session).length() > 0) Work.uploadNow(ctx, fresh = true)
        if (Prefs.diagQueue(ctx, session).length() > 0) Work.uploadDiagNow(ctx)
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
        val session = Work.activeSession(ctx) ?: return@withContext Result.success()
        val token = session.token
        val queue = Prefs.diagQueue(ctx, session)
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

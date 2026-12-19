package ir.faipco.portal

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.*
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Only inbox IDs, scoped to the immutable server registration. No URL, body or token. */
internal object NotificationClicks {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sending = mutableSetOf<Pair<Long, Long>>()
    private fun store(ctx: Context, device: Long) =
        ctx.getSharedPreferences("portal_clicks_v1_$device", Context.MODE_PRIVATE)

    internal fun pending(ctx: Context, device: Long) =
        store(ctx, device).all.keys.mapNotNull { it.toLongOrNull() }.sorted()

    internal fun save(ctx: Context, device: Long, id: Long): Boolean {
        require(device > 0 && id > 0)
        return store(ctx, device).edit().putBoolean(id.toString(), true).commit()
    }

    // Persist before handing off to the launcher. Network I/O never blocks the activity.
    fun clicked(ctx: Context, device: Long, id: Long) {
        val app = ctx.applicationContext
        val saved = runCatching { save(app, device, id) }.getOrDefault(false)
        if (!saved) {
            NativeInbox.confirmLater(app, device, id, "opened")
            return
        }
        io.launch { send(app, device, id) }
        val request = OneTimeWorkRequestBuilder<ClickRetryWorker>()
            .setInputData(workDataOf("device" to device, "id" to id))
            .setInitialDelay(15, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build()
        WorkManager.getInstance(app).enqueueUniqueWork("click-$device-$id", ExistingWorkPolicy.KEEP, request)
    }

    fun retry(ctx: Context) {
        val app = ctx.applicationContext
        io.launch {
            val device = Work.activeSession(app)?.deviceId ?: return@launch
            for (id in pending(app, device)) {
                if (!send(app, device, id)) break
            }
        }
    }

    internal fun send(ctx: Context, device: Long, id: Long,
                      confirm: (String, Long) -> Boolean = { token, item ->
                          Api.confirm(token, item, "opened").optBoolean("ok", false)
                      }): Boolean {
        val key = device to id
        if (!synchronized(sending) { sending.add(key) }) return false
        try {
            val prefs = store(ctx, device)
            if (!prefs.contains(id.toString())) return true
            val session = Work.activeSession(ctx) ?: return true
            if (session.deviceId != device) return true
            if (!confirm(session.token, id)) return false
            return prefs.edit().remove(id.toString()).commit()
        } catch (e: ApiException) {
            // Do not retry an obsolete registration in a tight loop or erase an unconfirmed click.
            return e.code in listOf(401, 403, 404, 409, 410)
        } catch (e: IOException) {
            return false
        } catch (e: org.json.JSONException) {
            return false
        } finally {
            synchronized(sending) { sending.remove(key) }
        }
    }
}

class ClickRetryWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val device = inputData.getLong("device", -1)
        val id = inputData.getLong("id", -1)
        if (device <= 0 || id <= 0 || NotificationClicks.send(applicationContext, device, id))
            Result.success() else Result.retry()
    }
}

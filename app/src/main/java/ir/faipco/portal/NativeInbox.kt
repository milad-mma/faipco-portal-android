package ir.faipco.portal

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.graphics.drawable.toBitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.work.*
import kotlinx.coroutines.*
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Direct HTTPS long poll while the process is available. WatchWorker recovers missed wakeups. */
internal object NativeInbox {
    internal const val CHANNEL = "portal_messages"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // A previous long poll can still belong to the old token for up to 45 seconds.
    // Fetch independently on successful status registration, before the web fallback.
    private val activation = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    fun linked() { activation.trySend(Unit) }

    fun start(context: Context) {
        val ctx = context.applicationContext
        NotificationClicks.retry(ctx)
        scope.launch { InboxNetworkReceiver.update(ctx) }
        scope.launch {
            for (event in activation) {
                try {
                    val current = Work.activeSession(ctx) ?: continue
                    NotificationClicks.retry(ctx)
                    receive(ctx, current, false)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    // Long poll and WatchWorker keep retrying.
                } catch (e: Exception) {
                    Diag.report(ctx, "NativeInbox", e)
                }
            }
        }
        poll(ctx)
    }

    private fun poll(context: Context) {
        val ctx = context.applicationContext
        scope.launch {
            var pause = 2000L
            while (isActive) {
                try {
                    val session = Work.activeSession(ctx)
                    if (session == null || !DeviceState.canShowMessages(ctx)) {
                        delay(15000)
                        continue
                    }
                    try {
                        receive(ctx, session, true)
                    } catch (e: ApiException) {
                        if (e.code == 401) Work.handleRevoked(ctx, session.token)
                        throw e
                    }
                    pause = 2000
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    delay(pause)
                    pause = (pause * 2).coerceAtMost(60000)
                }
            }
        }
    }

    fun receive(ctx: Context, session: DeviceSession, wait: Boolean) {
        if (!DeviceState.canShowMessages(ctx)) return
        val items = Api.inbox(session.token, wait)
        val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
        val logo by lazy { ctx.applicationInfo.loadIcon(ctx.packageManager).toBitmap(128, 128) }
        for (index in 0 until items.length()) {
            if (Work.activeSession(ctx) != session || !DeviceState.canShowMessages(ctx)) return
            val item = items.getJSONObject(index)
            val id = item.getLong("id")
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "پیام‌های پرتال", NotificationManager.IMPORTANCE_HIGH))
                val channel = manager.getNotificationChannel(CHANNEL) ?: return
                if (channel.importance == NotificationManager.IMPORTANCE_NONE) return
            }
            val tap = Intent(ctx, NotificationOpenActivity::class.java).apply {
                data = Uri.parse("faipco-inbox://item/${session.deviceId}/$id")
                putExtra("id", id)
                putExtra("device", session.deviceId ?: return)
                putExtra("path", item.optString("url"))
            }
            val intent = PendingIntent.getActivity(ctx, 0, tap, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val body = item.optString("body")
            val notification = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(item.optString("title"))
                .setLargeIcon(logo)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentText(body).setAutoCancel(true).setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(intent).build()
            if (Work.activeSession(ctx) != session || !DeviceState.canShowMessages(ctx)) return
            manager.notify("portal:$id", 1, notification)
            try {
                Api.confirm(session.token, id, "received")
            } catch (_: IOException) {
                confirmLater(ctx, session.deviceId ?: return, id, "received")
            }
        }
    }

    fun confirmLater(ctx: Context, device: Long, id: Long, action: String) {
        val request = OneTimeWorkRequestBuilder<NotificationReceiptWorker>().setInputData(
            workDataOf("id" to id, "device" to device, "action" to action))
            // A LAN-only phone can still acknowledge directly to the portal.
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("receipt-$device-$id-$action", ExistingWorkPolicy.KEEP, request)
    }
}

class NotificationOpenActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val device = intent.getLongExtra("device", -1)
        val id = intent.getLongExtra("id", -1)
        val path = intent.getStringExtra("path").orEmpty()
        val current = Work.activeSession(this)?.deviceId == device && id > 0
        if (current) runCatching { NotificationClicks.clicked(this, device, id) }
            .onFailure { Diag.report(this, "NotificationClick", it) }
        val target = if (current && path.startsWith("/") && !path.startsWith("//")) path else "/"
        startActivity(Intent(this, EntryActivity::class.java).setData(Uri.parse(BuildConfig.PORTAL_URL + target)))
        finish()
    }
}

class NotificationReceiptWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val session = Work.activeSession(applicationContext) ?: return@withContext Result.success()
        if (inputData.getLong("device", -1) != session.deviceId) return@withContext Result.success()
        try {
            Api.confirm(session.token, inputData.getLong("id", -1), inputData.getString("action") ?: "received")
            Result.success()
        } catch (e: ApiException) {
            if (e.code in listOf(401, 403, 404)) Result.success() else Result.retry()
        } catch (_: IOException) {
            Result.retry()
        }
    }
}

package ir.faipco.portal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkRequest
import androidx.work.*
import kotlinx.coroutines.*
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Android may deliver this explicit intent after reclaiming the process. */
class InboxNetworkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (intent.action != ACTION) return
        // Start a non-blocking check now, with durable recovery if Android reclaims us.
        NativeInbox.linked()
        val work = OneTimeWorkRequestBuilder<InboxReconnectWorker>()
            .setInitialDelay(10, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build()
        WorkManager.getInstance(app).enqueueUniqueWork("portal-inbox-network", ExistingWorkPolicy.REPLACE, work)
    }

    companion object {
        private const val ACTION = "ir.faipco.portal.INBOX_NETWORK"
        @Volatile private var enabled: Boolean? = null

        @Synchronized fun update(ctx: Context) {
            val app = ctx.applicationContext
            runCatching {
                val active = Work.activeSession(app)?.deviceId != null
                if (enabled == active) return
                val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
                // The receiver needs no extras from the system. Keep this explicit and immutable.
                val wake = PendingIntent.getBroadcast(app, 9101,
                    Intent(app, InboxNetworkReceiver::class.java).setAction(ACTION),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                if (active) {
                    // Local DNS and HTTPS can work without Google's validation service.
                    cm.registerNetworkCallback(NetworkRequest.Builder().build(), wake)
                } else {
                    cm.unregisterNetworkCallback(wake)
                }
                enabled = active
            }.onFailure { Diag.report(app, "InboxNetwork", it) }
        }
    }
}

class InboxReconnectWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val current = Work.activeSession(app) ?: return@withContext Result.success()
        NotificationClicks.retry(app)
        try {
            NativeInbox.receive(app, current, false)
            Result.success()
        } catch (e: ApiException) {
            if (e.code in listOf(401, 403, 404) || runAttemptCount >= 2) Result.success() else Result.retry()
        } catch (e: IOException) {
            if (runAttemptCount >= 2) Result.failure() else Result.retry()
        }
    }
}

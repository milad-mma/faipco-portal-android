package ir.faipco.portal

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object WidgetSummary {
    // Personal contents are memory-only. The launcher is explicitly redrawn on revocation.
    @Volatile private var summary: Pair<Long, JSONObject>? = null

    private fun installed(ctx: Context) = AppWidgetManager.getInstance(ctx)
        .getAppWidgetIds(ComponentName(ctx, QuickAccessWidget::class.java)).isNotEmpty()

    fun schedule(ctx: Context) {
        if (!installed(ctx)) return
        val manager = WorkManager.getInstance(ctx)
        val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        manager.enqueueUniquePeriodicWork("widget-summary", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WidgetWorker>(60, TimeUnit.MINUTES).setConstraints(network).build())
        manager.enqueueUniqueWork("widget-refresh", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<WidgetWorker>().setConstraints(network).build())
    }

    fun clear(ctx: Context) {
        summary = null
        if (installed(ctx)) QuickAccessWidget().redraw(ctx)
    }

    fun bind(ctx: Context, views: RemoteViews) {
        val data = summary?.second
        val content = if (data == null) "تردد و اطلاعیه‌ها · در انتظار اطلاعات" else buildString {
            val transits = data.optJSONArray("transits")
            append(data.optString("date")).append(" · ")
            when {
                transits == null -> append("تردد در دسترس نیست")
                transits.length() == 0 -> append("ترددی ثبت نشده")
                else -> {
                    append(transits.getString(0))
                    if (transits.length() > 1) append(" – ").append(transits.getString(transits.length() - 1))
                }
            }
            append("\nاطلاعیهٔ خوانده‌نشده: ").append(data.getInt("unread_total"))
            if (ctx.getSharedPreferences("widget_privacy", Context.MODE_PRIVATE).getBoolean("titles", false)) {
                val titles = data.getJSONArray("titles")
                for (i in 0 until titles.length()) append("\n").append(titles.getString(i))
            }
        }
        views.setTextViewText(R.id.widget_summary, content)
        val toggle = Intent(ctx, QuickAccessWidget::class.java).setAction("ir.faipco.portal.WIDGET_PRIVACY")
        views.setOnClickPendingIntent(R.id.widget_summary, PendingIntent.getBroadcast(ctx, 1410, toggle,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    suspend fun refresh(ctx: Context) {
        if (!installed(ctx)) return
        val session = Work.activeSession(ctx) ?: return clear(ctx)
        val id = session.deviceId ?: return clear(ctx)
        val data = Api.widget(session.token)
        DeviceRegistration.withCurrentSession(ctx, session) {
            summary = id to data
            QuickAccessWidget().redraw(ctx)
        }
    }
}

class WidgetWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            WidgetSummary.refresh(applicationContext)
            Result.success()
        } catch (e: ApiException) {
            WidgetSummary.clear(applicationContext)
            if (e.code >= 500) Result.retry() else Result.success()
        } catch (_: java.io.IOException) {
            WidgetSummary.clear(applicationContext)
            Result.retry()
        }
    }
}

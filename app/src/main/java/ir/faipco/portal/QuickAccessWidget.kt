package ir.faipco.portal

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews

/** Purely local 2x2 launcher widget; no sensitive portal data is stored or fetched. */
class QuickAccessWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        WidgetSummary.schedule(context)
        for (widgetId in appWidgetIds) updateWidget(context, appWidgetManager, widgetId)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        updateWidget(context, appWidgetManager, appWidgetId)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == "ir.faipco.portal.WIDGET_PRIVACY") {
            val prefs = context.getSharedPreferences("widget_privacy", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("titles", !prefs.getBoolean("titles", false)).apply()
            redraw(context)
        }
    }

    fun redraw(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(android.content.ComponentName(context, QuickAccessWidget::class.java))
        for (id in ids) updateWidget(context, manager, id)
    }

    private fun updateWidget(context: Context, manager: AppWidgetManager, id: Int) {
        val options = manager.getAppWidgetOptions(id)
        manager.updateAppWidget(id, createResponsiveViews(context, options))
    }

    private fun createResponsiveViews(context: Context, options: Bundle): RemoteViews {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            val sizes = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
            if (!sizes.isNullOrEmpty()) {
                // The host provides actual sizes in both portrait and landscape.
                return RemoteViews(sizes.distinct().associateWith { size ->
                    createViews(context, WidgetSizePolicy.layout(size.width, size.height))
                })
            }
        }
        // API 23-30 and older launchers: supply both orientations so a rotation
        // never reuses the tall layout in a short landscape widget area.
        val portraitHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 155)
        val landscapeWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 390)
        val landscapeHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
        val portrait = createViews(context, WidgetSizePolicy.layout(265f, portraitHeight.toFloat()))
        val landscape = createViews(context, WidgetSizePolicy.layout(landscapeWidth.toFloat(), landscapeHeight.toFloat()))
        return RemoteViews(landscape, portrait)
    }

    private fun createViews(context: Context, layoutId: Int): RemoteViews =
        RemoteViews(context.packageName, layoutId).apply {
            WidgetSummary.bind(context, this)

            for (link in WidgetDestinations.links) {
                setOnClickPendingIntent(link.rowId, pendingIntent(context, link))
            }
            setOnClickPendingIntent(
                R.id.widget_header,
                PendingIntent.getActivity(
                    context,
                    1400,
                    WidgetDestinations.openIntent(context, WidgetDestinations.dashboard),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }

    private fun pendingIntent(context: Context, link: WidgetDestinations.Link): PendingIntent =
        PendingIntent.getActivity(
            context,
            link.requestCode,
            WidgetDestinations.openIntent(context, link),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}

/** Three safe RemoteViews layouts cover tall, short, and wide-short widget placements. */
internal object WidgetSizePolicy {
    fun layout(widthDp: Float, heightDp: Float): Int = when {
        widthDp >= 350f && heightDp < 150f -> R.layout.faipco_quick_access_widget_wide
        heightDp < 185f -> R.layout.faipco_quick_access_widget_compact
        else -> R.layout.faipco_quick_access_widget
    }
}

/** Keep the home-screen widget aligned with the already-tested four static shortcuts. */
internal object WidgetDestinations {
    data class Link(val rowId: Int, val path: String, val requestCode: Int)

    val dashboard = Link(R.id.widget_dashboard_row, "/my-dashboard", 1401)
    val requests = Link(R.id.widget_requests_row, "/requests", 1402)
    val notices = Link(R.id.widget_notices_row, "/notices", 1403)
    val profile = Link(R.id.widget_profile_row, "/profile", 1404)
    val links = listOf(dashboard, requests, notices, profile)

    fun openIntent(context: Context, link: Link): Intent =
        Intent(context, EntryActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(BuildConfig.PORTAL_URL.trimEnd('/') + link.path)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}

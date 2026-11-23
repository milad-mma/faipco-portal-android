package ir.faipco.portal

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews

/** A purely local home-screen launcher for the four existing portal routes. */
class QuickAccessWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        for (widgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(widgetId, createViews(context))
        }
    }

    private fun createViews(context: Context): RemoteViews =
        RemoteViews(context.packageName, R.layout.faipco_quick_access_widget).apply {
            for (link in WidgetDestinations.links) {
                setOnClickPendingIntent(link.rowId, pendingIntent(context, link))
            }
            // The brand header also opens the existing dashboard via the app.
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
            link.requestCode, // Unique request code prevents rows from sharing a PendingIntent.
            WidgetDestinations.openIntent(context, link),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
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

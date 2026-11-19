package ir.faipco.portal

import android.app.NotificationManager
import android.content.Context
import android.os.Build

/** فقط پاک‌سازی کانال قدیمی تردد؛ اعلان‌های پرتال از طریق TWA مستقل‌اند. */
object Notifier {
    private const val LEGACY_ATTENDANCE_CHANNEL = "attendance"

    fun retireAttendanceChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.getSystemService(NotificationManager::class.java)
                ?.deleteNotificationChannel(LEGACY_ATTENDANCE_CHANNEL)
        }
    }
}

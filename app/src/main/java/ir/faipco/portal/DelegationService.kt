package ir.faipco.portal

import android.app.Notification
import android.graphics.drawable.Icon
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.toBitmap

/** Keep Chrome's delegated notification content and actions, using this flavor's branding. */
class DelegationService : com.google.androidbrowserhelper.trusted.DelegationService() {
    override fun onNotifyNotificationWithChannel(
        platformTag: String, platformId: Int, notification: Notification, channelName: String
    ): Boolean {
        val logo = applicationInfo.loadIcon(packageManager).toBitmap(128, 128)
        val branded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Notification.Builder.recoverBuilder(this, notification)
                .setSmallIcon(Icon.createWithResource(this, R.drawable.ic_notification))
                .setLargeIcon(logo)
                .build()
        } else {
            NotificationCompat.Builder(this, notification)
                .setSmallIcon(R.drawable.ic_notification)
                .setLargeIcon(logo)
                .build()
        }
        return super.onNotifyNotificationWithChannel(platformTag, platformId, branded, channelName)
    }
}

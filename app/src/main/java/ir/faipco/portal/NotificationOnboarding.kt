package ir.faipco.portal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * A one-time, optional Android 13+ prompt, independent of the portal's native
 * attendance/geofencing master switch. Neither grants website push permission
 * nor changes the user's consent: Android owns that decision.
 */
internal object NotificationOnboarding {
    private const val PREFS_NAME = "faipco"
    private const val ASKED_KEY = "notif_asked"

    fun shouldPrompt(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !wasPrompted(ctx) &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED

    fun wasPrompted(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(ASKED_KEY, false)

    /** Set before launching the system dialog, to avoid repeated prompts after process death. */
    fun markPrompted(ctx: Context) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(ASKED_KEY, true).apply()
    }
}

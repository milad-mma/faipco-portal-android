package ir.faipco.portal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import org.json.JSONObject
import java.util.Locale

/** وضعیت دسترسی‌ها و سرویس‌های گوشی؛ همان چیزی که به سرور گزارش می‌شود. */
object DeviceState {
    private fun granted(ctx: Context, perm: String) =
        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    fun coarseLocation(ctx: Context) = granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) || fineLocation(ctx)

    fun fineLocation(ctx: Context) = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)

    /** اندروید ۹ و قبل‌تر دسترسی جدای «همیشه» ندارد؛ همان دسترسی موقعیت کافی است. */
    fun backgroundLocation(ctx: Context) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) granted(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        else coarseLocation(ctx)

    fun notifications(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    fun canShowMessages(ctx: Context): Boolean {
        if (!notifications(ctx)) return false
        if (Build.VERSION.SDK_INT < 26) return true
        val manager = ctx.getSystemService(android.app.NotificationManager::class.java) ?: return false
        val channel = manager.getNotificationChannel(NativeInbox.CHANNEL)
        return channel?.importance != android.app.NotificationManager.IMPORTANCE_NONE
    }

    fun batteryUnrestricted(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun locationEnabled(ctx: Context): Boolean {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    fun hasGms(ctx: Context): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) == ConnectionResult.SUCCESS

    fun engine(ctx: Context) = if (hasGms(ctx)) "gms" else "platform"

    /** آمادگی واقعی قابلیت‌های موقعیت؛ اختیاری شدن ورود، نتیجه این بررسی را تغییر نمی‌دهد. */
    fun locationReady(ctx: Context): Boolean =
        fineLocation(ctx) && backgroundLocation(ctx) && locationEnabled(ctx)

    /** Entry policy does not alter OS grants or the truthful status payload below. */
    fun requiredGranted(ctx: Context): Boolean = PermissionPolicy.current(ctx).required.all {
        !applicable(ctx, it) || permissionGranted(ctx, it)
    }

    fun applicable(ctx: Context, permission: AppPermission): Boolean = when (permission) {
        AppPermission.KEEP_PERMISSIONS -> UnusedPermissions.state != UnusedPermissions.UNSUPPORTED && UnusedPermissions.state != UnusedPermissions.UNAVAILABLE
        AppPermission.BACKGROUND_LOCATION -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        AppPermission.AUTOSTART -> needsAutostart()
        else -> true
    }

    /** AUTOSTART is a self-confirmation, not a verified operating-system permission. */
    fun permissionGranted(ctx: Context, permission: AppPermission): Boolean = when (permission) {
        AppPermission.COARSE_LOCATION -> coarseLocation(ctx)
        AppPermission.KEEP_PERMISSIONS -> UnusedPermissions.state == UnusedPermissions.PRESERVED
        AppPermission.FINE_LOCATION -> fineLocation(ctx)
        AppPermission.BACKGROUND_LOCATION -> backgroundLocation(ctx)
        AppPermission.LOCATION_ENABLED -> locationEnabled(ctx)
        AppPermission.NOTIFICATIONS -> notifications(ctx)
        AppPermission.BATTERY_UNRESTRICTED -> batteryUnrestricted(ctx)
        AppPermission.AUTOSTART -> Prefs.autostartConfirmed(ctx)
    }

    fun needsAutostart(manufacturer: String = Build.MANUFACTURER ?: ""): Boolean {
        val name = manufacturer.lowercase(Locale.ROOT)
        return listOf("xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "vivo", "realme").any { name.contains(it) }
    }

    /** Compatibility for the previous single build option and its regression tests. */
    internal fun requiredGranted(ctx: Context, requireLocationOnEntry: Boolean): Boolean =
        notifications(ctx) && (!requireLocationOnEntry || locationReady(ctx))

    fun statusJson(ctx: Context): JSONObject {
        val count = Prefs.registeredCount(ctx)
        val registered = Prefs.registeredVersion(ctx) != null && backgroundLocation(ctx)
        return JSONObject()
            .put("coarse_location", coarseLocation(ctx))
            .put("keep_permissions", UnusedPermissions.grant())
            .put("fine_location", fineLocation(ctx))
            .put("background_location", backgroundLocation(ctx))
            .put("notifications", canShowMessages(ctx))
            .put("battery_unrestricted", batteryUnrestricted(ctx))
            .put("location_enabled", locationEnabled(ctx))
            .put("has_gms", hasGms(ctx))
            .put("engine", Prefs.registeredEngine(ctx) ?: engine(ctx))
            .put("geofences_registered", registered)
            .put("geofence_count", if (registered) count else 0)
            .put("app_version_code", BuildConfig.VERSION_CODE)
            .put("app_version_name", BuildConfig.VERSION_NAME.take(30))
            .put("os_version", (Build.VERSION.RELEASE ?: "").take(20))
            .put("sdk_int", Build.VERSION.SDK_INT)
    }

    fun registerInfo(ctx: Context): JSONObject = JSONObject()
        .put("device_uid", Prefs.deviceUid(ctx))
        .put("manufacturer", (Build.MANUFACTURER ?: "").take(60))
        .put("model", (Build.MODEL ?: "").take(80))
        .put("os_version", (Build.VERSION.RELEASE ?: "").take(20))
        .put("sdk_int", Build.VERSION.SDK_INT)
        .put("app_version_code", BuildConfig.VERSION_CODE)
        .put("app_version_name", BuildConfig.VERSION_NAME.take(30))
}

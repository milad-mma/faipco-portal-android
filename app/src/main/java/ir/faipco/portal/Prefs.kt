package ir.faipco.portal

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import android.util.Base64
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID

/** Snapshot of the credential and its server-side owner; tokens can rotate for the same device ID. */
data class DeviceSession(val token: String, val deviceId: Long?) {
    override fun toString(): String = "DeviceSession(deviceId=$deviceId)"
}

/** No credential is exposed to Android's PendingIntent or geofence request IDs. */
data class GeofenceIdentity(val deviceId: Long, val generation: String) {
    fun requestId(siteId: Int): String = "$deviceId:$generation:$siteId"

    fun siteId(requestId: String): Int? {
        val prefix = "$deviceId:$generation:"
        if (!requestId.startsWith(prefix)) return null
        return requestId.removePrefix(prefix).toIntOrNull()?.takeIf { it >= 0 }
    }
}

/** Raw OS registration retained for cleanup even after its owner is no longer current. */
data class GeofenceRegistration(val identity: GeofenceIdentity?, val siteIds: List<Int>)

/** The public attempt ID is safe for WorkManager input; its nonce stays in protected preferences. */
data class PendingLink(
    val id: String,
    val nonce: String,
    val createdAtMs: Long,
    val createdElapsedMs: Long,
    val bootCount: Int?,
) {
    override fun toString(): String = "PendingLink(id=$id, createdAtMs=$createdAtMs)"
}

/**
 * حافظه‌ی اپ:
 * - توکن دستگاه در EncryptedSharedPreferences (رمزشده با Android Keystore).
 * - شناسه‌ی نصب، تنظیمات محدوده‌ها و صف رویدادهای ارسال‌نشده در SharedPreferences معمولی.
 */
object Prefs {
    private const val PLAIN = "faipco"
    private const val SECURE = "faipco_secure"
    // Always acquire authLock before queueLock when both are needed.
    private val authLock = Any()
    private val featureLock = Any()
    private const val QUEUE_OWNER = "_faipco_device_id"

    private fun SharedPreferences.Editor.commitOrThrow() {
        if (!commit()) throw IOException("ذخیره اطلاعات اتصال گوشی ناموفق بود.")
    }

    private fun SharedPreferences.Editor.removePendingLink(): SharedPreferences.Editor =
        remove("link_id").remove("link_nonce").remove("link_created")
            .remove("link_created_elapsed").remove("link_boot_count")

    private fun plain(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PLAIN, Context.MODE_PRIVATE)

    @Volatile private var secureCache: SharedPreferences? = null

    private fun secure(ctx: Context): SharedPreferences = secureCache ?: synchronized(this) {
        secureCache ?: createSecure(ctx)
    }

    /** ساخت حافظه‌ی رمزشده (یک‌بار، داخل قفل؛ ساخت هم‌زمان کلید در چند رشته در بعضی گوشی‌ها خطا می‌دهد). */
    private fun createSecure(ctx: Context): SharedPreferences {
        val prefs = try {
            val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                ctx, SECURE, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (e: Exception) {
            // Keystore خراب (بعضی گوشی‌ها بعد از بازیابی): حافظه‌ی معمولی؛ کاربر در بدترین حالت دوباره فعال‌سازی می‌کند
            ctx.getSharedPreferences(SECURE + "_fallback", Context.MODE_PRIVATE)
        }
        secureCache = prefs
        return prefs
    }

    fun deviceUid(ctx: Context): String = synchronized(authLock) {
        val p = plain(ctx)
        p.getString("device_uid", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("device_uid", it).commitOrThrow()
        }
    }

    private fun sessionLocked(ctx: Context): DeviceSession? {
        val s = secure(ctx)
        val token = s.getString("device_token", null)?.takeIf { it.isNotBlank() } ?: return null
        return DeviceSession(token, s.getLong("device_id", 0L).takeIf { it > 0L })
    }

    fun session(ctx: Context): DeviceSession? = synchronized(authLock) { sessionLocked(ctx) }

    fun deviceToken(ctx: Context): String? = session(ctx)?.token

    /** Compatibility for old callers that do not yet know the device ID. Never infer a new token's owner. */
    fun setDeviceToken(ctx: Context, token: String?) = synchronized(authLock) {
        val s = secure(ctx)
        val e = s.edit()
        if (token == null || s.getString("device_token", null) != token) invalidateMonitoringLocked(ctx)
        if (token == null) {
            e.remove("device_token")
        } else {
            require(token.isNotBlank())
            if (s.getString("device_token", null) != token) e.remove("device_id")
            e.putString("device_token", token)
        }
        e.commitOrThrow()
    }

    /** Explicit manual registration wins over any previous automatic attempt. */
    fun setRegistration(ctx: Context, token: String, deviceId: Long) = synchronized(authLock) {
        require(token.isNotBlank() && deviceId > 0L)
        if (secure(ctx).getLong("device_id", 0L) != deviceId) invalidateMonitoringLocked(ctx)
        secure(ctx).edit().putString("device_token", token).putLong("device_id", deviceId)
            .removePendingLink().commitOrThrow()
    }

    /** The old owner ID is retained for audit only; a missing token must never confer queue ownership. */
    fun clearSessionIfToken(ctx: Context, expectedToken: String): Boolean = synchronized(authLock) {
        val s = secure(ctx)
        if (s.getString("device_token", null) != expectedToken) return@synchronized false
        invalidateMonitoringLocked(ctx)
        s.edit().remove("device_token").commitOrThrow()
        true
    }

    // ---------- کلید اصلی قابلیت اپ اندروید در پرتال («تنظیمات سامانه ← قابلیت اپ اندروید»)

    /**
     * آخرین وضعیت شناخته‌شده‌ی کلید قابلیت (پیش‌فرض روشن). خاموش ← اپ فقط پرتال را باز می‌کند: دسترسی نمی‌خواهد،
     * محدوده ثبت نمی‌کند و چیزی گزارش نمی‌دهد (سرور هم همه‌ی Endpointهای /mobile را 404 می‌دهد).
     */
    fun featureEnabled(ctx: Context): Boolean = synchronized(featureLock) {
        plain(ctx).getBoolean("feature_enabled", true)
    }

    fun setFeatureEnabled(ctx: Context, enabled: Boolean) = synchronized(featureLock) {
        plain(ctx).edit().putBoolean("feature_enabled", enabled).apply()
    }

    /** Portal-wide configuration is origin-bound and independent of accounts and geofence generations. */
    fun permissionPolicy(ctx: Context): PermissionPolicy = synchronized(featureLock) {
        val p = plain(ctx)
        if (!p.getBoolean("feature_enabled", true)) return@synchronized PermissionPolicy.NONE
        val cached = runCatching {
            if (p.getString("permission_policy_origin", null) != BuildConfig.PORTAL_URL) null
            else p.getString("permission_policy", null)?.let { PermissionPolicy.parse(JSONObject(it)) }
        }.getOrNull()
        cached ?: PermissionPolicy.bundled()
    }

    /** One transaction for the master switch and policy; returns the previous master state. */
    fun applyFeatureSettings(ctx: Context, settings: FeatureSettings): Boolean = synchronized(featureLock) {
        val p = plain(ctx)
        val wasEnabled = p.getBoolean("feature_enabled", true)
        val edit = p.edit().putBoolean("feature_enabled", settings.enabled)
        when (val update = settings.permissionPolicy) {
            PermissionPolicyUpdate.Bundled -> edit.remove("permission_policy").remove("permission_policy_origin")
            PermissionPolicyUpdate.Preserve -> Unit
            is PermissionPolicyUpdate.Replace -> edit
                .putString("permission_policy", update.policy.toJson().toString())
                .putString("permission_policy_origin", BuildConfig.PORTAL_URL)
        }
        edit.commitOrThrow()
        wasEnabled
    }

    /** OEM autostart has no reliable OS grant API; this is only the user's setup confirmation. */
    fun autostartConfirmed(ctx: Context): Boolean = plain(ctx).getBoolean("autostart_confirmed", false)

    fun setAutostartConfirmed(ctx: Context, confirmed: Boolean) {
        plain(ctx).edit().putBoolean("autostart_confirmed", confirmed).apply()
    }

    // ---------- راه‌اندازی اولیه و اتصال خودکار

    /** صفحه‌ی دسترسی‌های اولین اجرا یک‌بار نمایش داده شده است. */
    fun onboarded(ctx: Context): Boolean = plain(ctx).getBoolean("onboarded", false)

    fun setOnboarded(ctx: Context) {
        plain(ctx).edit().putBoolean("onboarded", true).apply()
    }

    /** Create a durable, uniquely identified automatic-link attempt. */
    fun beginLink(ctx: Context): PendingLink = synchronized(authLock) {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val pending = PendingLink(
            id = UUID.randomUUID().toString(),
            nonce = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP),
            createdAtMs = System.currentTimeMillis(),
            createdElapsedMs = Clock.elapsed(),
            bootCount = Clock.bootCount(ctx),
        )
        val e = secure(ctx).edit()
            .putString("link_id", pending.id).putString("link_nonce", pending.nonce)
            .putLong("link_created", pending.createdAtMs).putLong("link_created_elapsed", pending.createdElapsedMs)
        if (pending.bootCount == null) e.remove("link_boot_count") else e.putInt("link_boot_count", pending.bootCount)
        e.commitOrThrow()
        pending
    }

    private fun pendingLinkLocked(ctx: Context): PendingLink? {
        val s = secure(ctx)
        val id = s.getString("link_id", null)?.takeIf { it.isNotBlank() } ?: return null
        val nonce = s.getString("link_nonce", null)?.takeIf { it.isNotBlank() } ?: return null
        return PendingLink(
            id = id,
            nonce = nonce,
            createdAtMs = s.getLong("link_created", 0L),
            createdElapsedMs = s.getLong("link_created_elapsed", -1L),
            bootCount = if (s.contains("link_boot_count")) s.getInt("link_boot_count", 0) else null,
        )
    }

    fun pendingLink(ctx: Context): PendingLink? = synchronized(authLock) { pendingLinkLocked(ctx) }

    /**
     * Save a one-use response if the credential seen before its request is still current.
     * A new browser launch may already have created another pending attempt while HTTP was
     * running: retain that attempt, but do not lose the credential the server has just issued.
     * Credential replacement and consumption of this attempt are one durable transaction.
     */
    fun completeLink(
        ctx: Context,
        expectedId: String,
        expectedSession: DeviceSession?,
        token: String,
        deviceId: Long,
    ): Boolean =
        synchronized(authLock) {
            require(token.isNotBlank() && deviceId > 0L)
            if (sessionLocked(ctx) != expectedSession) return@synchronized false
            if (secure(ctx).getLong("device_id", 0L) != deviceId) invalidateMonitoringLocked(ctx)
            val editor = secure(ctx).edit().putString("device_token", token).putLong("device_id", deviceId)
            if (pendingLinkLocked(ctx)?.id == expectedId) editor.removePendingLink()
            editor.commitOrThrow()
            true
        }

    fun discardLink(ctx: Context, expectedId: String): Boolean = synchronized(authLock) {
        if (pendingLinkLocked(ctx)?.id != expectedId) return@synchronized false
        secure(ctx).edit().removePendingLink().commitOrThrow()
        true
    }

    // Compatibility wrappers; new workers should use attempt IDs and the compare-and-set methods above.
    fun newLinkNonce(ctx: Context): String = beginLink(ctx).nonce

    fun linkNonce(ctx: Context): Pair<String, Long>? = pendingLink(ctx)?.let { it.nonce to it.createdAtMs }

    fun clearLinkNonce(ctx: Context) = synchronized(authLock) {
        secure(ctx).edit().removePendingLink().commitOrThrow()
    }

    /** Cached configuration is usable only by the server device identity that fetched it. */
    fun geofenceConfig(ctx: Context): JSONObject? = synchronized(authLock) {
        val owner = sessionLocked(ctx)?.deviceId ?: return@synchronized null
        val p = plain(ctx)
        if (p.getLong("geofence_config_owner", 0L) != owner) return@synchronized null
        p.getString("geofence_config", null)?.let { JSONObject(it) }
    }

    fun setGeofenceConfig(ctx: Context, json: JSONObject, owner: DeviceSession): Boolean = synchronized(authLock) {
        val deviceId = owner.deviceId ?: return@synchronized false
        if (sessionLocked(ctx) != owner) return@synchronized false
        plain(ctx).edit().putString("geofence_config", json.toString())
            .putLong("geofence_config_owner", deviceId).commitOrThrow()
        true
    }

    private fun storedGeofenceIdentityLocked(ctx: Context): GeofenceIdentity? {
        val p = plain(ctx)
        val deviceId = p.getLong("geofence_owner", 0L).takeIf { it > 0L } ?: return null
        val generation = p.getString("geofence_generation", null)?.takeIf { it.isNotBlank() } ?: return null
        return GeofenceIdentity(deviceId, generation)
    }

    private fun geofenceIdentityLocked(ctx: Context): GeofenceIdentity? {
        val p = plain(ctx)
        if (!featureEnabled(ctx) || !p.getBoolean("geofence_active", false)) return null
        val owner = sessionLocked(ctx)?.deviceId ?: return null
        if (p.getLong("geofence_config_owner", 0L) != owner || !p.contains("geofence_config")) return null
        return storedGeofenceIdentityLocked(ctx)?.takeIf { it.deviceId == owner }
    }

    fun geofenceIdentity(ctx: Context): GeofenceIdentity? = synchronized(authLock) { geofenceIdentityLocked(ctx) }

    /** Receiver state changes and its enqueue must share this lock with credential replacement. */
    fun withGeofenceIdentity(ctx: Context, expected: GeofenceIdentity, action: () -> Unit): Boolean = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) != expected) return@synchronized false
        action()
        true
    }

    /** Also allows Online to stop its callback while no monitoring identity is active. */
    internal fun withMonitoringState(ctx: Context, action: (GeofenceIdentity?) -> Unit) = synchronized(authLock) {
        action(geofenceIdentityLocked(ctx))
    }

    private fun clearPresenceLocked(ctx: Context, editor: SharedPreferences.Editor): SharedPreferences.Editor {
        editor.remove("inside_sites").remove("inside_since_elapsed")
            .remove("last_online_elapsed").remove("last_alive_elapsed")
        plain(ctx).all.keys.filter {
            it.startsWith("enter_elapsed_") || it.startsWith("enter_boot_") || it.startsWith("inside_notified_")
        }.forEach { editor.remove(it) }
        return editor
    }

    private fun invalidateMonitoringLocked(ctx: Context) {
        // Persist invalidation before publishing another owner. If either store fails, fail
        // closed; never let cached presence be adopted by the replacement credential.
        val e = plain(ctx).edit().remove("geofence_config").remove("geofence_config_owner")
            .putBoolean("geofence_active", false).remove("registered_version")
            .putInt("registered_count", 0).remove("registered_engine")
        clearPresenceLocked(ctx, e).commitOrThrow()
        // Keep the old raw identity/site IDs until GeofenceController removes their OS registrations.
    }

    fun beginGeofenceRegistration(
        ctx: Context, owner: DeviceSession, siteIds: List<Int> = emptyList(),
    ): GeofenceIdentity? = synchronized(authLock) {
        val deviceId = owner.deviceId ?: return@synchronized null
        if (sessionLocked(ctx) != owner || !featureEnabled(ctx) ||
            plain(ctx).getLong("geofence_config_owner", 0L) != deviceId) return@synchronized null
        val identity = GeofenceIdentity(deviceId, UUID.randomUUID().toString())
        val e = plain(ctx).edit().putLong("geofence_owner", deviceId)
            .putString("geofence_generation", identity.generation).putBoolean("geofence_active", true)
            .putString("registered_sites", siteIds.joinToString(","))
            .remove("registered_version").putInt("registered_count", 0).remove("registered_engine")
        clearPresenceLocked(ctx, e).commitOrThrow()
        identity
    }

    /** Stop accepting callbacks before the first asynchronous OS removal operation. */
    fun deactivateGeofences(
        ctx: Context, expectedSession: DeviceSession? = session(ctx),
    ): GeofenceRegistration? = synchronized(authLock) {
        if (sessionLocked(ctx) != expectedSession) return@synchronized null
        val old = GeofenceRegistration(storedGeofenceIdentityLocked(ctx), registeredSiteIds(ctx))
        val e = plain(ctx).edit().putBoolean("geofence_active", false)
            .remove("registered_version").putInt("registered_count", 0).remove("registered_engine")
        clearPresenceLocked(ctx, e).commitOrThrow()
        old
    }

    fun registeredVersion(ctx: Context): String? = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) null else plain(ctx).getString("registered_version", null)
    }

    fun setRegistered(ctx: Context, version: String?, count: Int, engine: String?) = synchronized(authLock) {
        plain(ctx).edit().putString("registered_version", version).putInt("registered_count", count)
            .putString("registered_engine", engine).apply()
    }

    fun registeredCount(ctx: Context): Int = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) 0 else plain(ctx).getInt("registered_count", 0)
    }
    fun registeredEngine(ctx: Context): String? = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) null else plain(ctx).getString("registered_engine", null)
    }

    fun registeredSiteIds(ctx: Context): List<Int> = synchronized(authLock) {
        (plain(ctx).getString("registered_sites", null) ?: "").split(",").mapNotNull { it.toIntOrNull() }
    }

    fun setRegisteredSiteIds(ctx: Context, ids: List<Int>) = synchronized(authLock) {
        plain(ctx).edit().putString("registered_sites", ids.joinToString(",")).apply()
    }

    // ---------- صف‌ها؛ شناسه مالک فقط محلی است و هرگز به API فرستاده نمی‌شود.

    private val queueLock = Any()
    private const val EVENT_QUEUE = "event_queue"
    private const val ONLINE_QUEUE = "online_queue"
    private const val DIAG_QUEUE = "diag_queue"

    private fun enqueue(ctx: Context, key: String, event: JSONObject, sync: Boolean = false, cap: Int? = null) =
        synchronized(authLock) {
            // Missing sessions are intentionally unowned, even if device_id from an old session remains.
            val owner = sessionLocked(ctx)?.deviceId
            val owned = JSONObject(event.toString()).apply {
                put(QUEUE_OWNER, owner ?: JSONObject.NULL)
            }
            synchronized(queueLock) {
                val arr = readQueue(ctx, key)
                arr.put(owned)
                // Attendance/online queues keep owner-mismatched records; diagnostics retain their old cap.
                val stored = if (cap != null && arr.length() > cap) {
                    JSONArray().apply {
                        for (i in arr.length() - cap until arr.length()) put(arr.getJSONObject(i))
                    }
                } else arr
                val editor = plain(ctx).edit().putString(key, stored.toString())
                if (sync) editor.commitOrThrow() else editor.apply()
            }
        }

    /** Raw local snapshot, including quarantined data. Use only for counts/diagnostics, never an API body. */
    private fun readQueue(ctx: Context, key: String): JSONArray = synchronized(queueLock) {
        JSONArray(plain(ctx).getString(key, null) ?: "[]")
    }

    /** Legacy/unknown and other owners remain stored; only this credential's proven owner can be sent. */
    private fun readOwnedQueue(ctx: Context, key: String, owner: DeviceSession): JSONArray = synchronized(queueLock) {
        val deviceId = owner.deviceId?.takeIf { it > 0L } ?: return@synchronized JSONArray()
        val stored = readQueue(ctx, key)
        JSONArray().apply {
            for (i in 0 until stored.length()) {
                val event = stored.getJSONObject(i)
                if (!event.isNull(QUEUE_OWNER) && event.optLong(QUEUE_OWNER, -1L) == deviceId) {
                    put(JSONObject(event.toString()).apply { remove(QUEUE_OWNER) })
                }
            }
        }
    }

    // Called only with the authenticated status response for this token. Never infer ownership
    // from a personnel code, the current login or an untagged legacy event.
    internal fun reclaimEvents(ctx: Context, token: String, previous: JSONArray): Boolean = synchronized(authLock) {
        val session = sessionLocked(ctx) ?: return@synchronized false
        val current = session.deviceId ?: return@synchronized false
        if (session.token != token || previous.length() == 0) return@synchronized false
        val ids = (0 until previous.length()).map { previous.optLong(it, -1L) }.filter { it > 0 && it != current }.toSet()
        synchronized(queueLock) {
            val events = readQueue(ctx, EVENT_QUEUE)
            var changed = false
            for (i in 0 until events.length()) {
                val event = events.getJSONObject(i)
                if (event.optLong(QUEUE_OWNER, -1L) in ids) {
                    event.put(QUEUE_OWNER, current)
                    changed = true
                }
            }
            if (changed) plain(ctx).edit().putString(EVENT_QUEUE, events.toString()).commitOrThrow()
            changed
        }
    }

    private fun remove(ctx: Context, key: String, ids: Set<String>, owner: Long? = null) = synchronized(queueLock) {
        val arr = readQueue(ctx, key)
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            if (e.optString("id") !in ids || (owner != null && e.optLong(QUEUE_OWNER, -1L) != owner)) kept.put(e)
        }
        plain(ctx).edit().putString(key, kept.toString()).apply()
    }

    fun enqueueEvent(ctx: Context, event: JSONObject) = enqueue(ctx, EVENT_QUEUE, event, sync = true)
    fun queue(ctx: Context): JSONArray = readQueue(ctx, EVENT_QUEUE)
    fun queue(ctx: Context, owner: DeviceSession): JSONArray = readOwnedQueue(ctx, EVENT_QUEUE, owner)
    fun removeEvents(ctx: Context, ids: Set<String>, session: DeviceSession? = Prefs.session(ctx)) {
        session?.deviceId?.let { remove(ctx, EVENT_QUEUE, ids, it) }
    }

    /** Number retained locally for another or unknown owner, suitable for a non-sensitive status message. */
    fun heldEventCount(ctx: Context, currentSession: DeviceSession? = session(ctx)): Int = synchronized(queueLock) {
        val currentId = currentSession?.deviceId
        val stored = readQueue(ctx, EVENT_QUEUE)
        var held = 0
        for (i in 0 until stored.length()) {
            val event = stored.getJSONObject(i)
            if (currentId == null || event.isNull(QUEUE_OWNER) || event.optLong(QUEUE_OWNER, -1L) != currentId) held++
        }
        held
    }

    fun enqueueOnline(ctx: Context, event: JSONObject) = enqueue(ctx, ONLINE_QUEUE, event, cap = 1500)
    fun onlineQueue(ctx: Context): JSONArray = readQueue(ctx, ONLINE_QUEUE)
    fun onlineQueue(ctx: Context, owner: DeviceSession): JSONArray = readOwnedQueue(ctx, ONLINE_QUEUE, owner)
    fun removeOnline(ctx: Context, ids: Set<String>) = remove(ctx, ONLINE_QUEUE, ids)

    fun enqueueDiag(ctx: Context, event: JSONObject, sync: Boolean = false) = enqueue(ctx, DIAG_QUEUE, event, sync, cap = 50)
    fun diagQueue(ctx: Context): JSONArray = readQueue(ctx, DIAG_QUEUE)
    fun diagQueue(ctx: Context, owner: DeviceSession): JSONArray = readOwnedQueue(ctx, DIAG_QUEUE, owner)
    fun removeDiag(ctx: Context, ids: Set<String>) = remove(ctx, DIAG_QUEUE, ids)

    // ---------- لحظه‌ی «ورود» (ENTER) هر سایت در موتور گوگل، تا «حضور» (DWELL) که دیرتر می‌آید با همان زمان ثبت شود

    /**
     * کرنومتر لحظه‌ی ENTER سایت (یا -1). فقط در همان روشن شدن گوشی معتبر است: شماره‌ی روشن شدن کنارش ذخیره می‌شود و
     * اگر فرق کند (ری‌استارت؛ کرنومتر از صفر شروع شده) -1 برمی‌گردد.
     */
    fun enterElapsed(ctx: Context, siteId: Int): Long = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) return@synchronized -1L
        val p = plain(ctx)
        val boot = Clock.bootCount(ctx) ?: -1
        if (p.getInt("enter_boot_$siteId", -1) != boot) return@synchronized -1L
        p.getLong("enter_elapsed_$siteId", -1L)
    }

    fun setEnterElapsed(ctx: Context, siteId: Int, value: Long?) = synchronized(authLock) {
        val e = plain(ctx).edit()
        if (value == null) {
            e.remove("enter_elapsed_$siteId").remove("enter_boot_$siteId")
        } else {
            e.putLong("enter_elapsed_$siteId", value).putInt("enter_boot_$siteId", Clock.bootCount(ctx) ?: -1)
        }
        e.apply()
    }

    /** آیا برای حضور فعلی در این سایت اعلان ورود (آفلاین) داده شده؟ با خروج پاک می‌شود. */
    fun insideNotified(ctx: Context, siteId: Int): Boolean = synchronized(authLock) {
        geofenceIdentityLocked(ctx) != null && plain(ctx).getBoolean("inside_notified_$siteId", false)
    }

    fun setInsideNotified(ctx: Context, siteId: Int, value: Boolean) = synchronized(authLock) {
        plain(ctx).edit().putBoolean("inside_notified_$siteId", value).apply()
    }

    /** همه‌ی ENTERهای نگه‌داشته‌شده پاک می‌شوند (وقتی محدوده‌ها برداشته می‌شوند یا «داخل محدوده» از نو شروع می‌شود). */
    fun clearEnterElapsed(ctx: Context) = synchronized(authLock) {
        val p = plain(ctx)
        val e = p.edit()
        p.all.keys
            .filter { it.startsWith("enter_elapsed_") || it.startsWith("enter_boot_") || it.startsWith("inside_notified_") }
            .forEach { e.remove(it) }
        e.apply()
    }

    // ---------- داخل کدام محدوده‌ها هستیم (از رویدادهای ورود/خروج Geofencing)

    fun insideSites(ctx: Context): Set<Int> = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) return@synchronized emptySet()
        (plain(ctx).getString("inside_sites", null) ?: "").split(",").mapNotNull { it.toIntOrNull() }.toSet()
    }

    fun setInsideSites(ctx: Context, ids: Set<Int>) = synchronized(authLock) {
        plain(ctx).edit().putString("inside_sites", ids.joinToString(",")).apply()
        // «داخل محدوده» از نو شروع شد (برداشتن محدوده‌ها، خاموش شدن GPS با خروج دیرتر، ...): ENTER کهنه نباید ساعت ورود
        // بعدی شود (رسیدن ۷:۰۰، رفتن با GPS خاموش، برگشتن ۹:۳۰ ← ورود باید ۹:۳۰ باشد)
        if (ids.isEmpty()) clearEnterElapsed(ctx)
    }

    /** کرنومتر آخرین تأیید «داخل محدوده» (رویداد ورود/حضور)؛ بعد از ری‌استارت گوشی معتبر نیست (پاک می‌شود). */
    fun insideSinceElapsed(ctx: Context): Long = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) -1L else plain(ctx).getLong("inside_since_elapsed", -1L)
    }

    fun setInsideSinceElapsed(ctx: Context, value: Long) = synchronized(authLock) {
        plain(ctx).edit().putLong("inside_since_elapsed", value).apply()
    }

    /** کرنومتر (elapsedRealtime) آخرین ثبت «آنلاین شد»؛ برای جلوگیری از ثبت‌های پشت سر هم با هر تغییر شبکه. */
    fun lastOnlineElapsed(ctx: Context): Long = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) -1L else plain(ctx).getLong("last_online_elapsed", -1L)
    }

    fun setLastOnlineElapsed(ctx: Context, value: Long) = synchronized(authLock) {
        plain(ctx).edit().putLong("last_online_elapsed", value).apply()
    }

    fun lastAliveElapsed(ctx: Context): Long = synchronized(authLock) {
        if (geofenceIdentityLocked(ctx) == null) -1L else plain(ctx).getLong("last_alive_elapsed", -1L)
    }

    fun setLastAliveElapsed(ctx: Context, value: Long) = synchronized(authLock) {
        plain(ctx).edit().putLong("last_alive_elapsed", value).apply()
    }

    /**
     * آیا گوشی از آخرین اجرای اپ خاموش/روشن شده؟ (شماره‌ی روشن شدن یا عقب رفتن کرنومتر). WorkManager کارها را بعد از
     * ری‌استارت هم اجرا می‌کند، گاهی پیش از BOOT_COMPLETED یا وقتی گوشی «اجرای خودکار» را بسته است؛ در این حالت
     * «داخل محدوده» و نسخه‌ی ثبت‌شده‌ی محدوده‌ها کهنه‌اند و پاک می‌شوند تا دوباره ثبت شوند.
     */
    fun rebootedSinceLastSeen(ctx: Context): Boolean {
        val p = plain(ctx)
        val boot = Clock.bootCount(ctx) ?: -1
        val now = Clock.elapsed()
        val lastBoot = p.getInt("seen_boot", -2)
        val lastElapsed = p.getLong("seen_elapsed", -1L)
        val rebooted = (boot >= 0 && lastBoot != -2 && boot != lastBoot) || (lastElapsed >= 0 && now < lastElapsed)
        val e = p.edit().putInt("seen_boot", boot).putLong("seen_elapsed", now)
        if (rebooted) {
            e.putString("inside_sites", "").putString("registered_version", null).putLong("inside_since_elapsed", -1L)
            p.all.keys.filter { it.startsWith("enter_elapsed_") || it.startsWith("enter_boot_") }.forEach { e.remove(it) }
        }
        e.apply()
        return rebooted
    }

    /** آخرین وضعیت گزارش‌شده به سرور (JSON)؛ وضعیت فقط وقتی عوض شده باشد دوباره فرستاده می‌شود. */
    fun lastStatusSent(ctx: Context): String? = plain(ctx).getString("last_status_sent", null)

    fun setLastStatusSent(ctx: Context, value: String?) {
        plain(ctx).edit().putString("last_status_sent", value).apply()
    }
}

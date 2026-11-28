package ir.faipco.portal

import android.content.Context
import org.json.JSONObject

/** Stable names match the existing permission-status payload; autostart is local confirmation only. */
enum class AppPermission(val wireName: String) {
    COARSE_LOCATION("coarse_location"),
    KEEP_PERMISSIONS("keep_permissions"),
    FINE_LOCATION("fine_location"),
    BACKGROUND_LOCATION("background_location"),
    LOCATION_ENABLED("location_enabled"),
    NOTIFICATIONS("notifications"),
    BATTERY_UNRESTRICTED("battery_unrestricted"),
    AUTOSTART("autostart"),
}

/**
 * Entry requirements, never permission grants or feature switches. A false requirement
 * means optional: it does not revoke an OS permission or disable permitted monitoring.
 */
data class PermissionPolicy private constructor(val declaredRequired: Set<AppPermission>) {
    /** Background access always needs foreground access, including on Android before API 29. */
    val required: Set<AppPermission> = declaredRequired +
        if (AppPermission.BACKGROUND_LOCATION in declaredRequired && AppPermission.COARSE_LOCATION !in declaredRequired) setOf(AppPermission.FINE_LOCATION) else emptySet()

    fun isRequired(permission: AppPermission): Boolean = permission in required

    fun isRequiredByDependency(permission: AppPermission): Boolean =
        permission in required && permission !in declaredRequired

    internal fun toJson(): JSONObject = JSONObject()
        .put("schema_version", 1)
        .put("required", JSONObject().apply {
            AppPermission.values().forEach { put(it.wireName, it in declaredRequired) }
        })

    companion object {
        val NONE = of(emptySet())

        fun of(required: Set<AppPermission>): PermissionPolicy = PermissionPolicy(required.toSet())

        /** Independent build defaults retain the previous all-location fallback. */
        fun bundled(): PermissionPolicy = of(buildSet {
            if (BuildConfig.REQUIRE_FINE_LOCATION_ON_ENTRY) add(AppPermission.FINE_LOCATION)
            if (BuildConfig.REQUIRE_BACKGROUND_LOCATION_ON_ENTRY) add(AppPermission.BACKGROUND_LOCATION)
            if (BuildConfig.REQUIRE_LOCATION_SERVICES_ON_ENTRY) add(AppPermission.LOCATION_ENABLED)
            if (BuildConfig.REQUIRE_NOTIFICATIONS_ON_ENTRY) add(AppPermission.NOTIFICATIONS)
            if (BuildConfig.REQUIRE_BATTERY_UNRESTRICTED_ON_ENTRY) add(AppPermission.BATTERY_UNRESTRICTED)
            if (BuildConfig.REQUIRE_AUTOSTART_ON_ENTRY) add(AppPermission.AUTOSTART)
        })

        /** The cached master-off state suppresses every native entry requirement. */
        fun current(ctx: Context): PermissionPolicy = Prefs.permissionPolicy(ctx)

        /**
         * Additive future field on GET /mobile/app/latest. The current portal omits it.
         * A valid legacy response resets defaults; invalid/unsupported data preserves the
         * last validated policy. Neither strings nor numbers are coerced into booleans.
         */
        fun fromLatestResponse(response: JSONObject): PermissionPolicyUpdate {
            if (!response.has("permission_policy")) return PermissionPolicyUpdate.Bundled
            val policy = parse(response.opt("permission_policy")) ?: return PermissionPolicyUpdate.Preserve
            return PermissionPolicyUpdate.Replace(policy)
        }

        internal fun parse(value: Any?): PermissionPolicy? {
            val json = value as? JSONObject ?: return null
            val version = json.opt("schema_version") as? Number ?: return null
            if (version.toDouble() != 1.0) return null
            val fields = json.opt("required") as? JSONObject ?: return null
            val required = bundled().declaredRequired.toMutableSet()
            for (permission in AppPermission.values()) {
                if (!fields.has(permission.wireName)) continue
                val flag = fields.opt(permission.wireName) as? Boolean ?: return null
                if (flag) required.add(permission) else required.remove(permission)
            }
            return of(required)
        }
    }
}

sealed class PermissionPolicyUpdate {
    object Bundled : PermissionPolicyUpdate()
    object Preserve : PermissionPolicyUpdate()
    data class Replace(val policy: PermissionPolicy) : PermissionPolicyUpdate()
}

/** A null fetch result means unknown/network failure and must not replace saved state. */
data class FeatureSettings(
    val enabled: Boolean,
    val permissionPolicy: PermissionPolicyUpdate = PermissionPolicyUpdate.Preserve,
)

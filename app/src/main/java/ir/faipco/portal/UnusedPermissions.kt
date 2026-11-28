package ir.faipco.portal

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants.*

internal object UnusedPermissions {
    const val UNAVAILABLE = 4
    const val UNKNOWN = 0
    const val UNSUPPORTED = 1
    const val PRESERVED = 2
    const val RESTRICTED = 3

    @Volatile var state = UNKNOWN
        private set

    fun grant(): Boolean? = when (state) {
        PRESERVED -> true
        RESTRICTED -> false
        else -> null
    }

    fun refresh(ctx: Context, onChanged: () -> Unit) {
        val result = PackageManagerCompat.getUnusedAppRestrictionsStatus(ctx.applicationContext)
        result.addListener({
            state = when (runCatching { result.get() }.getOrNull()) {
                FEATURE_NOT_AVAILABLE -> UNSUPPORTED
                DISABLED -> PRESERVED
                API_30_BACKPORT, API_30, API_31 -> RESTRICTED
                else -> UNAVAILABLE
            }
            onChanged()
        }, ContextCompat.getMainExecutor(ctx))
    }
}

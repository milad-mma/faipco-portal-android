package ir.faipco.portal

/** Very short process-local coalescing; callers serialize access with the refresh mutex. */
internal class FeatureRefreshCache {
    private var fetchedAt: Long? = null
    private var snapshot: FeatureSettings? = null

    fun current(elapsedMs: Long): FeatureSettings? {
        val age = fetchedAt?.let { elapsedMs - it } ?: return null
        return snapshot?.takeIf { age in 0 until 5_000L }
    }

    fun record(elapsedMs: Long, settings: FeatureSettings) {
        snapshot = settings
        fetchedAt = elapsedMs
    }

    fun invalidate() {
        snapshot = null
        fetchedAt = null
    }
}

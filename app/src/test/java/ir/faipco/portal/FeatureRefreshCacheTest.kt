package ir.faipco.portal

import org.junit.Assert.*
import org.junit.Test

class FeatureRefreshCacheTest {
    @Test
    fun coalescingExpiresAfterFiveSecondsAndCannotSurviveClockRollback() {
        val cache = FeatureRefreshCache()
        val settings = FeatureSettings(true, PermissionPolicyUpdate.Bundled)
        assertNull(cache.current(100L))
        cache.record(100L, settings)
        assertSame(settings, cache.current(100L))
        assertSame(settings, cache.current(5_099L))
        assertNull(cache.current(5_100L))
        assertNull(cache.current(99L))
    }

    @Test
    fun explicitEndpointOffInvalidationCannotReturnRecentOnSnapshot() {
        val cache = FeatureRefreshCache()
        cache.record(100L, FeatureSettings(true))
        cache.invalidate()
        assertNull(cache.current(101L))
        val off = FeatureSettings(false)
        cache.record(102L, off)
        assertSame(off, cache.current(103L))
    }
}

package ir.faipco.portal

import org.junit.Assert.*
import org.junit.Test

class AutoLinkPolicyTest {
    @Test fun slowLoginIsNotCutOffAtFiveOrFifteenMinutes() {
        assertFalse(AutoLinkPolicy.expired(1_000, 3, 1_000 + 6 * 60_000, 3))
        assertFalse(AutoLinkPolicy.expired(1_000, 3, 1_000 + 16 * 60_000, 3))
    }

    @Test fun abandonedAttemptHasABoundedLifetime() {
        assertTrue(AutoLinkPolicy.expired(1_000, 3, 1_000 + AutoLinkPolicy.PENDING_WINDOW_MS, 3))
    }

    @Test fun rebootOrElapsedClockResetExpiresOldAttempt() {
        assertTrue(AutoLinkPolicy.expired(1_000, 3, 2_000, 4))
        assertTrue(AutoLinkPolicy.expired(10_000, null, 100, null))
        assertFalse(AutoLinkPolicy.expired(1_000, null, 2_000, null))
    }

    @Test fun throttlingAndServerFailureAreRetryableButConsumedCodeIsNot() {
        for (code in listOf(408, 425, 429, 500, 503, 599)) assertTrue(AutoLinkPolicy.transientHttp(code))
        for (code in listOf(400, 401, 403, 404, 410, 422)) assertFalse(AutoLinkPolicy.transientHttp(code))
    }

    @Test fun pollingSlowsAfterTheFirstMinuteAndWorkerSlicesStayShort() {
        assertEquals(5_000L, AutoLinkPolicy.pollDelayMs(10_000))
        assertEquals(15_000L, AutoLinkPolicy.pollDelayMs(61_000))
        assertTrue(AutoLinkPolicy.WORK_SLICE_MS < 10 * 60_000)
    }
}

package ir.faipco.portal

/** Bounded waiting for a web login. Server code lifetime starts only after the web claim. */
internal object AutoLinkPolicy {
    const val PENDING_WINDOW_MS = 30 * 60_000L
    const val WORK_SLICE_MS = 2 * 60_000L
    const val WORK_INPUT_ID = "link_attempt_id"

    fun expired(
        createdElapsedMs: Long,
        createdBootCount: Int?,
        nowElapsedMs: Long,
        currentBootCount: Int?,
    ): Boolean {
        if (createdBootCount != null && currentBootCount != null && createdBootCount != currentBootCount) return true
        val age = nowElapsedMs - createdElapsedMs
        return createdElapsedMs < 0 || age < 0 || age >= PENDING_WINDOW_MS
    }

    fun pollDelayMs(ageMs: Long): Long = if (ageMs < 60_000L) 5_000L else 15_000L

    fun transientHttp(code: Int): Boolean = code == 408 || code == 425 || code == 429 || code in 500..599
}

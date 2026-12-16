package com.planyourtv.policy

/**
 * The rest interval after a child entertainment session. Whether the segment ended naturally,
 * the child exited early, the parent ended it, or the screen-off deadline expired, the child
 * waits one configured rest before any child entry can start again.
 *
 * The duration is always read from the live configuration: a parent's edit must reach the
 * settlement of a running session and an already running break, instead of waiting for the
 * next session. The runtime re-anchors a running break to the same session end whenever the
 * configured value changes, so an edit only changes how long the break lasts.
 *
 * A parent takeover is the exception: the parent is about to use the TV, so the child's rest
 * does not begin. A mode switch is also a bookkeeping end: the caller stops the old mode's rest
 * cursor instead of carrying it into the new mode. Midnight/window rollovers add no rest, and a
 * spent daily quota already locks the child on its own.
 */
object LocalRestPolicy {
    fun restSeconds(
        configuredRestMinutes: Int,
        endReason: PolicyEndReason,
        skipRest: Boolean = false,
    ): Long {
        if (skipRest) return 0L
        if (endReason == PolicyEndReason.DAILY_LIMIT ||
            endReason == PolicyEndReason.WINDOW_END
        ) {
            return 0L
        }
        return configuredRestMinutes.coerceAtLeast(0).toLong() * 60L
    }

    /** Epoch millis at which the rest ends; zero when there is no rest. */
    fun restUntilEpochMs(endedAtEpochMs: Long, restSeconds: Long): Long =
        if (endedAtEpochMs <= 0L || restSeconds <= 0L) {
            0L
        } else {
            endedAtEpochMs + restSeconds * 1_000L
        }

    /**
     * Whole display seconds left in the rest, rounded up. The fraction matters: flooring a
     * sub-second remainder to zero would let an automatic tick start the next segment early,
     * and would show the manual entries as usable before the rest really ends.
     */
    fun remainingSeconds(breakUntilEpochMs: Long, nowEpochMs: Long): Long =
        if (breakUntilEpochMs > nowEpochMs) {
            ((breakUntilEpochMs - nowEpochMs + 999L) / 1_000L).coerceAtLeast(1L)
        } else {
            0L
        }
}

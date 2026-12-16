package com.planyourtv.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForceLockTimingTest {
    private val boot = BootEvidence("boot-a", 10_000L)
    private val startedWall = 1_700_000_000_000L
    private val startedElapsed = 200_000L
    private val duration = 30 * 60_000L
    private val lease = ForceLockLease(
        leaseId = "fkl-1",
        startedWallMs = startedWall,
        startedElapsedMs = startedElapsed,
        durationMs = duration,
        untilWallMs = startedWall + duration,
        boot = boot,
    )

    private fun now(
        wallDeltaMs: Long,
        elapsedDeltaMs: Long,
        bootEvidence: BootEvidence = boot,
    ) = RecoveryNow(
        wallMs = startedWall + wallDeltaMs,
        elapsedMs = startedElapsed + elapsedDeltaMs,
        asleepMs = 0L,
        boot = bootEvidence,
    )

    @Test
    fun sameBootUsesMonotonicElapsedAndIgnoresWallClockChanges() {
        assertEquals(
            duration - 60_000L,
            ForceLockTiming.remainingMs(lease, now(wallDeltaMs = 0L, elapsedDeltaMs = 60_000L)),
        )
        // A wall-clock change on the same boot must not change the remaining duration.
        assertEquals(
            duration - 60_000L,
            ForceLockTiming.remainingMs(
                lease,
                now(wallDeltaMs = 10 * 60_000L, elapsedDeltaMs = 60_000L),
            ),
        )
        assertEquals(
            duration - 120_000L,
            ForceLockTiming.remainingMs(
                lease,
                now(wallDeltaMs = -10 * 60_000L, elapsedDeltaMs = 120_000L),
            ),
        )
    }

    @Test
    fun sameBootCountsScreenOffBecauseElapsedKeepsRunning() {
        val asleep = now(wallDeltaMs = 5 * 60_000L, elapsedDeltaMs = 5 * 60_000L)
            .copy(asleepMs = 5 * 60_000L)
        assertEquals(duration - 5 * 60_000L, ForceLockTiming.remainingMs(lease, asleep))
    }

    @Test
    fun aNewBootFallsBackToTheWallDeadline() {
        val otherBoot = BootEvidence("boot-b", 20_000L)
        assertEquals(
            10 * 60_000L,
            ForceLockTiming.remainingMs(
                lease,
                now(wallDeltaMs = 20 * 60_000L, elapsedDeltaMs = 0L, bootEvidence = otherBoot),
            ),
        )
        assertEquals(
            0L,
            ForceLockTiming.remainingMs(
                lease,
                now(wallDeltaMs = 30 * 60_000L, elapsedDeltaMs = 0L, bootEvidence = otherBoot),
            ),
        )
    }

    @Test
    fun missingOrRolledBackElapsedEvidenceUsesWallAndClampsToTheChosenDuration() {
        val noBoot = BootEvidence()
        assertEquals(
            15 * 60_000L,
            ForceLockTiming.remainingMs(
                lease,
                now(wallDeltaMs = 15 * 60_000L, elapsedDeltaMs = 0L, bootEvidence = noBoot),
            ),
        )
        // Wall clock moved backwards: never extend beyond the duration the parent chose.
        assertEquals(
            duration,
            ForceLockTiming.remainingMs(
                lease,
                now(wallDeltaMs = -30 * 60_000L, elapsedDeltaMs = 0L, bootEvidence = noBoot),
            ),
        )
        // Uptime went backwards on the same boot: the wall deadline is the safe fallback.
        assertEquals(
            20 * 60_000L,
            ForceLockTiming.remainingMs(
                lease,
                now(wallDeltaMs = 10 * 60_000L, elapsedDeltaMs = -1_000L),
            ),
        )
    }

    @Test
    fun expiryIsExclusiveAndSecondsRoundUp() {
        assertTrue(ForceLockTiming.isActive(lease, now(0L, 0L)))
        assertEquals(1_800L, ForceLockTiming.remainingSeconds(lease, now(0L, 0L)))
        assertEquals(1L, ForceLockTiming.remainingSeconds(lease, now(0L, duration - 1L)))
        assertFalse(ForceLockTiming.isActive(lease, now(0L, duration)))
        assertEquals(0L, ForceLockTiming.remainingSeconds(lease, now(0L, duration)))
    }

    @Test
    fun durationBoundsMatchTheProductContract() {
        assertFalse(ForceLockTiming.isValidMinutes(4))
        assertTrue(ForceLockTiming.isValidMinutes(5))
        assertTrue(ForceLockTiming.isValidMinutes(120))
        assertFalse(ForceLockTiming.isValidMinutes(121))
    }

    @Test
    fun thePhonePickerHasItsOwnOneToTwentyFourHourRange() {
        assertFalse(ForceLockTiming.isValidRemoteMinutes(0))
        assertTrue(ForceLockTiming.isValidRemoteMinutes(1))
        assertTrue(ForceLockTiming.isValidRemoteMinutes(1440))
        assertFalse(ForceLockTiming.isValidRemoteMinutes(1441))
        // The LOCAL Web keeps its 5–120 range; the remote range must not widen it.
        assertFalse(ForceLockTiming.isValidMinutes(1))
        assertFalse(ForceLockTiming.isValidMinutes(1440))
    }
}
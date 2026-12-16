package com.planyourtv.policy.quiz

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The extra-practice choice must be source-agnostic. These cases pin the gate
 * itself, including the regression where a zero-threshold round with a net-zero
 * group was wrongly settled without offering another group.
 */
class QuizExtraPracticeGateTest {
    @Test
    fun zeroGrantBelowCapStillOffers() {
        assertTrue(
            offer(
                unlockReached = true,
                thresholdSeconds = 0,
                grantSeconds = 0,
                capSeconds = 1_800,
            ),
        )
    }

    @Test
    fun quotaExhaustedDoesNotOffer() {
        assertFalse(
            offer(
                unlockReached = true,
                thresholdSeconds = 0,
                grantSeconds = 0,
                capSeconds = 1_800,
                quotaRemainingSeconds = 0,
            ),
        )
    }

    @Test
    fun reachingTheCapDoesNotOffer() {
        assertFalse(
            offer(
                unlockReached = true,
                thresholdSeconds = 0,
                grantSeconds = 1_800,
                capSeconds = 1_800,
            ),
        )
    }

    @Test
    fun anUnreachableThresholdDoesNotOffer() {
        assertFalse(
            offer(
                unlockReached = false,
                thresholdSeconds = 2_000,
                scoringCeilingSeconds = 1_800,
                grantSeconds = 0,
                capSeconds = 1_800,
            ),
        )
    }

    @Test
    fun anUnreachedButReachableThresholdOffers() {
        assertTrue(
            offer(
                unlockReached = false,
                thresholdSeconds = 600,
                scoringCeilingSeconds = 10_800,
                grantSeconds = 0,
                capSeconds = 1_800,
            ),
        )
    }

    @Test
    fun disabledOrIncompleteBatchDoesNotOffer() {
        assertFalse(offer(enabled = false))
        assertFalse(offer(fullBatchAvailable = false))
    }

    @Test
    fun aZeroCeilingDoesNotOffer() {
        assertFalse(offer(capSeconds = 0))
    }

    private fun offer(
        enabled: Boolean = true,
        unlockReached: Boolean = true,
        thresholdSeconds: Int = 0,
        scoringCeilingSeconds: Int = 1_800,
        grantSeconds: Long = 0,
        capSeconds: Long = 1_800,
        quotaRemainingSeconds: Long? = null,
        fullBatchAvailable: Boolean = true,
    ): Boolean = QuizExtraPracticeGate.canOffer(
        enabled = enabled,
        unlockReached = unlockReached,
        thresholdSeconds = thresholdSeconds,
        scoringCeilingSeconds = scoringCeilingSeconds,
        grantSeconds = grantSeconds,
        capSeconds = capSeconds,
        quotaRemainingSeconds = quotaRemainingSeconds,
        fullBatchAvailable = fullBatchAvailable,
    )
}
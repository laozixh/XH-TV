package com.planyourtv.policy.quiz

import kotlin.math.min

/**
 * Source-agnostic gate for the group-end extra-practice choice.
 *
 * The question source only changes where the next group comes from and how the
 * scoring ceiling is computed. Whether the child is offered another group must
 * not depend on it: local and hosted rounds use this same rule.
 *
 * A zero current grant is not a stop condition. When `minUnlockSeconds == 0`
 * every round is already unlocked, so a net-zero group still has room to earn
 * time until the effective ceiling (session cap or today's remaining quota).
 * Only a full batch, a reachable threshold, and `grant < ceiling` are required.
 */
object QuizExtraPracticeGate {
    fun canOffer(
        enabled: Boolean,
        unlockReached: Boolean,
        thresholdSeconds: Int,
        scoringCeilingSeconds: Int,
        grantSeconds: Long,
        capSeconds: Long,
        quotaRemainingSeconds: Long?,
        fullBatchAvailable: Boolean,
    ): Boolean {
        if (!enabled || !fullBatchAvailable) return false
        // More questions cannot unlock a threshold above the scoring ceiling.
        if (!unlockReached && thresholdSeconds > scoringCeilingSeconds) return false
        val ceiling = min(capSeconds, quotaRemainingSeconds ?: capSeconds)
        return grantSeconds < ceiling
    }
}
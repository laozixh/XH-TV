package com.acplus.tv.quiz

import com.planyourtv.policy.quiz.QuizScoring
import com.planyourtv.policy.quiz.QuizScoringV6
import com.planyourtv.policy.quiz.QuizSession

/**
 * Exact payout of a round, in seconds.
 *
 * A v6 round — local bank or cloud pack — pays the profile frozen at start, so
 * the report shows exactly what the member config promised and both sides use
 * the same formula; cloud rounds keep the pack's per-round cap, local rounds
 * leave that job to the day's quota. A v5 record keeps the minute engine it was
 * created with, and null means v2/v3/v4 records use the legacy fields handled
 * directly by [QuizChallenge].
 */
object QuizSettlement {
    fun earnedSeconds(session: QuizSession): Int? {
        val run = session.run ?: return null
        val profile = session.rewardProfile
        if (session.originSchemaVersion >= 6 && profile != null) {
            return QuizScoringV6.score(
                session.items,
                run.submissions,
                profile,
                // 云端题包冻结了主后端的单轮上限，本地题库没有单轮上限（由当日
                // 额度在启动时收口）；两边只在取包来源上不同，结算口径一致。
                applyCap = QuizChallenge.isCloudSession(session),
            ).earnedSeconds
        }
        return when {
            session.originSchemaVersion >= 5 ->
                QuizScoring.score(
                    session.items,
                    run.submissions,
                    session.config,
                    applyCap = false,
                ).earnedMinutes * 60
            else -> null
        }
    }
}
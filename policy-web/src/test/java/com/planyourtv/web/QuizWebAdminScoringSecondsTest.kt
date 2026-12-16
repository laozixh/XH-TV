package com.planyourtv.web

import com.planyourtv.policy.quiz.QuizDifficultySeconds
import com.planyourtv.policy.quiz.QuizRewardProfile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page may send exact difficulty seconds next to the legacy minute fields.
 * Absent seconds keep a cached page save on the minute conversion; a partial or
 * out-of-range set is rejected instead of silently mixing units.
 */
class QuizWebAdminScoringSecondsTest {
    @Test
    fun absentSecondsKeepTheLegacyMinutePath() {
        val parsed = QuizWebAdmin.parseScoringSeconds(
            JSONObject().put("easyRewardMinutes", 1).put("minUnlockMinutes", 10),
        )

        assertTrue(parsed is QuizWebAdmin.ScoringSecondsParse.Absent)
    }

    @Test
    fun aPartialSetIsRejected() {
        val parsed = QuizWebAdmin.parseScoringSeconds(
            JSONObject()
                .put("easyRewardSeconds", 90)
                .put("mediumRewardSeconds", 120),
        )

        assertTrue(parsed is QuizWebAdmin.ScoringSecondsParse.Invalid)
    }

    @Test
    fun outOfRangeOrFractionalSecondsAreRejected() {
        assertTrue(parseAll(easyReward = 1801) is QuizWebAdmin.ScoringSecondsParse.Invalid)
        assertTrue(parseAll(easyReward = -1) is QuizWebAdmin.ScoringSecondsParse.Invalid)
        assertTrue(
            QuizWebAdmin.parseScoringSeconds(scoringJson(10.5)) is
                QuizWebAdmin.ScoringSecondsParse.Invalid,
        )
    }

    @Test
    fun exactSecondsAreParsed() {
        val parsed = parseAll(easyReward = 90, mediumReward = 150, hardReward = 240)

        assertTrue(parsed is QuizWebAdmin.ScoringSecondsParse.Present)
        val seconds = (parsed as QuizWebAdmin.ScoringSecondsParse.Present).seconds
        assertEquals(90, seconds.correct.easy)
        assertEquals(150, seconds.correct.medium)
        assertEquals(240, seconds.correct.hard)
        assertEquals(5, seconds.penalty.easy)
        assertEquals(15, seconds.penalty.medium)
        assertEquals(25, seconds.penalty.hard)
    }

    @Test
    fun theResponseEchoCarriesTheExactSeconds() {
        val target = JSONObject()

        QuizWebAdmin.putScoringSeconds(
            target,
            QuizRewardProfile(
                correctSeconds = QuizDifficultySeconds(easy = 90, medium = 150, hard = 240),
                penaltySeconds = QuizDifficultySeconds(easy = 5, medium = 15, hard = 25),
                maxEarnedSeconds = 1800,
                minUnlockSeconds = 600,
            ),
        )

        assertEquals(90, target.getInt("easyRewardSeconds"))
        assertEquals(150, target.getInt("mediumRewardSeconds"))
        assertEquals(240, target.getInt("hardRewardSeconds"))
        assertEquals(5, target.getInt("easyPenaltySeconds"))
        assertEquals(15, target.getInt("mediumPenaltySeconds"))
        assertEquals(25, target.getInt("hardPenaltySeconds"))
    }

    @Test
    fun noProfileMeansNoEchoFields() {
        val target = JSONObject()

        QuizWebAdmin.putScoringSeconds(target, null)

        assertTrue(!target.has("easyRewardSeconds"))
    }

    private fun parseAll(
        easyReward: Number = 60,
        mediumReward: Number = 120,
        hardReward: Number = 300,
    ) = QuizWebAdmin.parseScoringSeconds(
        scoringJson(easyReward, mediumReward, hardReward),
    )

    private fun scoringJson(
        easyReward: Number = 60,
        mediumReward: Number = 120,
        hardReward: Number = 300,
    ) = JSONObject()
        .put("easyRewardSeconds", easyReward)
        .put("mediumRewardSeconds", mediumReward)
        .put("hardRewardSeconds", hardReward)
        .put("easyPenaltySeconds", 5)
        .put("mediumPenaltySeconds", 15)
        .put("hardPenaltySeconds", 25)
}
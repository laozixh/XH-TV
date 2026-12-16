package com.planyourtv.quiz

import com.planyourtv.policy.quiz.QuizConfig
import com.planyourtv.policy.quiz.QuizConfigDocument
import com.planyourtv.policy.quiz.QuizDifficultySeconds
import com.planyourtv.policy.quiz.QuizLegacyRules
import com.planyourtv.policy.quiz.QuizLevel
import com.planyourtv.policy.quiz.QuizRewardMode
import com.planyourtv.policy.quiz.QuizRewardProfile
import org.json.JSONObject

/**
 * Projects an old challenge-config form onto the active QCD.
 *
 * The old page knows only the default profile, the legacy minute fields and one
 * answerDisplaySec. Everything it cannot express — weekday/weekend profiles,
 * unknown extension fields, feedback rules it did not send — must survive a
 * save from a page that predates them.
 */
object QuizLegacyConfigAdapter {
    /** Only fields the request actually carried are applied; null means keep. */
    data class FeedbackOverride(
        val extraHoldSec: Int? = null,
        val answerRevealSec: Int? = null,
        val autoNext: Boolean? = null,
    )

    /**
     * Exact per-difficulty seconds from the newer web page. The minute fields
     * stay the fallback for a cached page, but a QCD stores seconds, so the
     * minute round-trip must not truncate a sub-minute reward.
     */
    data class ScoringSecondsOverride(
        val correct: QuizDifficultySeconds,
        val penalty: QuizDifficultySeconds,
    )

    fun apply(
        current: QuizConfigDocument,
        config: QuizConfig,
        feedback: FeedbackOverride,
        hasAnswerDisplaySec: Boolean,
        levels: List<QuizLevel>?,
        /**
         * Tri-state so a cached page that predates extra practice does not wipe
         * a parent's setting by saving the rest of the form.
         */
        extraPracticeEnabled: Boolean? = null,
        /**
         * Tri-state for the same reason: a cached page that predates pinyin
         * must not wipe a parent's choice by saving the rest of the form.
         */
        showPinyin: Boolean? = null,
        /**
         * Tri-state for the same reason: a cached page that predates the
         * dictation key hints must not reset a parent's choice to the default
         * by saving the rest of the form.
         */
        dictationHintLetters: Int? = null,
        /**
         * Null means the request came from a page that predates the unit switch;
         * the legacy minute fields are then converted as before.
         */
        scoringSeconds: ScoringSecondsOverride? = null,
    ): QuizConfigDocument {
        val extensions = JSONObject(current.extensions.toString())
        if (hasAnswerDisplaySec) {
            // Legacy echo only: it never becomes the v6 feedback hold.
            val local = JSONObject(extensions.optJSONObject("local")?.toString() ?: "{}")
            local.put("legacyAnswerDisplaySec", config.answerDisplaySec)
            extensions.put("local", local)
        }
        if (showPinyin != null) {
            // Mark the switch as parent-visible from now on: an older local
            // document's false is a missing mapping, not a parent choice.
            val local = JSONObject(extensions.optJSONObject("local")?.toString() ?: "{}")
            local.put("pinyinConfigured", true)
            extensions.put("local", local)
        }
        val currentFeedback = current.rules.feedback
        return current.copy(
            rules = current.rules.copy(
                questionCount = config.pullCount,
                timeLimitSec = config.defaultTimeLimitSec,
                feedback = currentFeedback.copy(
                    extraHoldSec = feedback.extraHoldSec ?: currentFeedback.extraHoldSec,
                    answerRevealSec = feedback.answerRevealSec ?: currentFeedback.answerRevealSec,
                    autoNext = feedback.autoNext ?: currentFeedback.autoNext,
                ),
                shuffleOptions = config.shuffleOptions,
                showPinyin = showPinyin ?: current.rules.showPinyin,
                dictationHintLetters = dictationHintLetters
                    ?: current.rules.dictationHintLetters,
                extraPractice = if (extraPracticeEnabled == null) {
                    current.rules.extraPractice
                } else {
                    current.rules.extraPractice.copy(enabled = extraPracticeEnabled)
                },
                legacy = QuizLegacyRules(
                    minCorrectCount = config.minCorrectCount,
                    minutesPerPoint = config.minutesPerPoint,
                    minutesPerQuestion = config.minutesPerQuestion,
                    pointsPerQuestion = config.pointsPerQuestion,
                ),
            ),
            reward = current.reward.copy(
                mode = QuizRewardMode.DIFFICULTY_SECONDS,
                // weekday/weekend stay as they are: the old form edits only default.
                profiles = current.reward.profiles.copy(
                    default = QuizRewardProfile(
                        correctSeconds = scoringSeconds?.correct ?: QuizDifficultySeconds(
                            easy = config.easyRewardMinutes * 60,
                            medium = config.mediumRewardMinutes * 60,
                            hard = config.hardRewardMinutes * 60,
                        ),
                        penaltySeconds = scoringSeconds?.penalty ?: QuizDifficultySeconds(
                            easy = config.easyPenaltyMinutes * 60,
                            medium = config.mediumPenaltyMinutes * 60,
                            hard = config.hardPenaltyMinutes * 60,
                        ),
                        maxEarnedSeconds = config.maxEarnedMinutes * 60,
                        minUnlockSeconds = config.minUnlockMinutes * 60,
                    ),
                ),
            ),
            levels = levels?.mapIndexed { index, level ->
                QuizLocalConfigDocument.levelDoc(level, index)
            } ?: current.levels,
            extensions = extensions,
        )
    }
}

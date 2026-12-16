package com.planyourtv.policy.quiz

/**
 * TV v1 execution limits. A document that exceeds them is rejected as a whole;
 * callers must keep the previous active document instead of trimming fields.
 */
object QuizDeviceCapabilities {
    const val MAX_LEVELS = QUIZ_DOC_MAX_LEVELS
    /**
     * 2026-12-03: the main backend, QB and the TV share one technical ceiling of
     * 1000 questions per round. The TV executes the parent's remote count as-is;
     * a lower TV-only cap used to reject valid remote documents and left the
     * entry stuck on the previous member's configuration.
     */
    const val CLOUD_MAX_QUESTIONS = QUIZ_DOC_MAX_QUESTION_COUNT
    const val LOCAL_MAX_QUESTIONS = QUIZ_DOC_MAX_QUESTION_COUNT
    /** Same ceiling as the QCD validator; a longer timer is already invalid there. */
    const val MAX_TIME_LIMIT_SEC = QUIZ_DOC_MAX_TIME_LIMIT_SEC

    fun issues(document: QuizConfigDocument, cloudRound: Boolean): List<QuizDocIssue> {
        val issues = mutableListOf<QuizDocIssue>()
        val types = document.questionPolicy.allowedTypes +
            document.levels.flatMap { it.questionTypes }
        if (QuizQuestionType.FILL in types ||
            QuizCapability.FILL in document.requirements.required
        ) {
            issues.issue("questionPolicy.allowedTypes", "UNSUPPORTED_FILL")
        }
        if (document.rules.feedback.autoNext ||
            QuizCapability.FEEDBACK_AUTO_NEXT in document.requirements.required
        ) {
            issues.issue("rules.feedback.autoNext", "UNSUPPORTED_AUTO_NEXT")
        }
        if (cloudRound && document.rules.questionCount > CLOUD_MAX_QUESTIONS) {
            issues.issue(
                "rules.questionCount",
                "QUESTION_COUNT_EXCEEDS_CAPABILITY",
                requested = document.rules.questionCount,
                max = CLOUD_MAX_QUESTIONS,
            )
        }
        if (document.rules.timeLimitSec > MAX_TIME_LIMIT_SEC) {
            issues.issue(
                "rules.timeLimitSec",
                "TIME_LIMIT_OVER_MAX",
                requested = document.rules.timeLimitSec,
                max = MAX_TIME_LIMIT_SEC,
            )
        }
        if (document.levels.size > MAX_LEVELS) {
            issues.issue(
                "levels",
                "LEVEL_LIMIT_20",
                requested = document.levels.size,
                max = MAX_LEVELS,
            )
        }
        return issues
    }

    private fun MutableList<QuizDocIssue>.issue(
        field: String,
        code: String,
        requested: Int? = null,
        max: Int? = null,
    ) {
        add(QuizDocIssue(field, code, requested, max))
    }
}
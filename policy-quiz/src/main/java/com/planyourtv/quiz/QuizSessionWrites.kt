package com.planyourtv.quiz

import com.planyourtv.policy.quiz.QuizSession

/**
 * Session-derived values shared by the shell's recovery pipeline and the web page.
 *
 * The mapping from a stored session's submitted answers to the question-cache rows is
 * business logic, not shell state: both the TV recovery path and the quiz page's
 * delete-session route must produce the same rows.
 */
object QuizSessionWrites {
    /** True when the round's questions live on the cloud side. */
    fun isCloudSession(session: QuizSession): Boolean =
        session.source == QuizSessionScopes.CLOUD_SESSION_SOURCE

    /** Maps a session's submissions onto the shared question cache. */
    fun answerWrites(session: QuizSession): List<QuizQuestionCache.AnswerWrite> {
        val run = session.run ?: return emptyList()
        return run.submissions.mapNotNull { submission ->
            val item = session.items.firstOrNull { it.questionId == submission.questionId }
                ?: return@mapNotNull null
            val selected = submission.selectedIndex?.let { displayIndex ->
                if (item.optionOrder.isEmpty()) displayIndex else item.optionOrder.getOrNull(displayIndex)
            }
            val selectedIndices = submission.selectedIndices.mapNotNull { displayIndex ->
                if (item.optionOrder.isEmpty()) displayIndex else item.optionOrder.getOrNull(displayIndex)
            }
            QuizQuestionCache.AnswerWrite(
                cacheId = item.cacheId,
                questionId = item.questionId,
                selectedIndex = selected,
                correct = submission.correct,
                timedOut = submission.timedOut,
                answeredAt = submission.answeredAt,
                selectedIndices = selectedIndices,
            )
        }
    }
}
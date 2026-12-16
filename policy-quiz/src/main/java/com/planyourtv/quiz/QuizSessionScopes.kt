package com.planyourtv.quiz

import com.planyourtv.policy.quiz.QuizSession

/**
 * Question-cache scope for a stored session.
 *
 * Cloud rounds own their questions on the server (unified runs) or are pre-unified leftovers
 * discarded elsewhere; neither has a local cache scope. Everything else lives in the local
 * bank, regardless of which shell stored it.
 */
object QuizSessionScopes {
    const val CLOUD_SESSION_SOURCE = "cloud"

    fun localScopeFor(session: QuizSession): String? {
        if (session.source == CLOUD_SESSION_SOURCE) return null
        return QuizQuestionCache.LOCAL_SCOPE
    }
}
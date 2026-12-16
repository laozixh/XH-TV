package com.planyourtv.policy.quiz

/**
 * Dictation needs more time than a read-aloud prompt: the child listens,
 * reads the phonetic and types every letter. Both seeded rows and AI rows use
 * this table so neither path invents its own numbers.
 */
object QuizDictationTiming {
    const val EASY_SEC = 30
    const val MEDIUM_SEC = 45
    const val HARD_SEC = 60

    fun forDifficulty(difficulty: String): Int = when (difficulty) {
        "easy" -> EASY_SEC
        "medium" -> MEDIUM_SEC
        "hard" -> HARD_SEC
        else -> error("unknown dictation difficulty: $difficulty")
    }
}
package com.planyourtv.quiz

import com.planyourtv.policy.PolicyMode

/**
 * Shell-provided seams for the shared quiz business layer.
 *
 * The TV app implements this with the mode coordinator and the upstream quiz access session.
 * A phone shell implements the same contract with its own runtime. The shared layer never
 * branches on the shell type; when a value is unavailable the implementation must fail
 * explicitly instead of inventing a default.
 */
interface QuizHost {
    /** Current LOCAL / CLOUD / NONE mode. */
    fun mode(): PolicyMode

    /** True while a parent page holds the quiz admin session. */
    fun parentPageInUse(): Boolean

    /**
     * True while the shell is fetching the bound TV's cloud quiz document. The quiz UI shows
     * "syncing" instead of turning the missing document into a "parent has not configured it"
     * prompt; a shell without a cloud document source keeps the default false.
     */
    fun cloudQuizSyncing(): Boolean = false

    /**
     * True when the shell can present read-aloud questions (microphone capture and SOE
     * scoring). A TV shell keeps the default false and never imports that bank, so it must
     * not receive a starter level it cannot run.
     */
    fun readAloudSupported(): Boolean = false
}

object QuizHostHolder {
    private var installed: QuizHost? = null

    fun install(host: QuizHost) {
        installed = host
    }

    fun require(): QuizHost =
        installed ?: error("QuizHost is not installed; install the shell host before using quiz stores")

    fun installedOrNull(): QuizHost? = installed
}
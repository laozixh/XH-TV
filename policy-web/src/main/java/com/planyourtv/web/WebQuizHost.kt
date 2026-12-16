package com.planyourtv.web

import android.content.Context
import com.planyourtv.quiz.QuizSpeechSource
import com.planyourtv.quiz.ReadAloudScoreRequest
import com.planyourtv.quiz.ReadAloudScoreResult
import com.planyourtv.quiz.ReadAloudScoringStore

/**
 * Shell hooks for the quiz configuration page.
 *
 * The shared page owns routing, validation, authorization and the JSON contract. The shell
 * owns the cloud configuration-sync engine, the AI speech credential and cloud-round
 * cleanup, because those also react to binding and mode changes outside the page.
 */
interface WebQuizHost {
    /**
     * Whether this shell mounts the parent-center pages. On a bound TV the quiz shell is
     * redirected to the parent-center page at the token root.
     */
    fun parentCenterEnabled(): Boolean

    /** Whether the quiz configuration currently has a cloud owner. */
    fun quizConfigCloudManaged(): Boolean

    /** Applies the cloud copy; [force] refreshes even without a known revision change. */
    fun refreshQuizConfigFromCloud(force: Boolean)

    /** Publishes a local edit to the cloud owner, if any. */
    fun afterQuizConfigLocalEdit()

    /** Re-evaluates ownership after the editing member or their scopes changed. */
    fun afterQuizConfigLocalScopeChange()

    /** Explicit user retry of a pending upload or a failed refresh. */
    fun retryQuizConfigSync()

    /** Adopts the remote copy after a conflict was shown to the parent. */
    fun useRemoteQuizConfigAfterConflict()

    /** Drops shell-owned cloud quiz state; a local bank and a local round must survive. */
    fun discardCloudQuizState()

    /** Whether the shell has a configured DeepSeek speech credential. */
    fun quizDeepSeekTtsAvailable(): Boolean

    /** Plays one preview utterance through the shell's audio pipeline. */
    fun previewQuizSpeech(context: Context, source: QuizSpeechSource, voiceId: String)

    /**
     * Whether this shell hosts the Tencent SOE scorer. Only the phone shell
     * records and scores read-aloud, so TV shells keep the default refusal.
     */
    fun readAloudScorerAvailable(): Boolean = false

    /**
     * Scores the built-in sample with [credentials] or, when null, the saved
     * key. Blocks for the network round trip; the caller is a NanoHTTPD worker
     * thread. Never called when [readAloudScorerAvailable] is false.
     */
    fun scoreReadAloudSample(
        request: ReadAloudScoreRequest,
        credentials: ReadAloudScoringStore.Credentials? = null,
    ): ReadAloudScoreResult =
        throw UnsupportedOperationException("read-aloud scoring is not hosted here")
}